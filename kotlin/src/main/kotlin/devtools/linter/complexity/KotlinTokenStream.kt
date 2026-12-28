package devtools.linter.complexity

import devtools.linter.conventions.TokenPatternMatcher
import devtools.linter.kdoc.KDocBuffer
import devtools.linter.style.LambdaMethodReferenceTracker
import devtools.linter.unused.UnusedImportTracker
import java.io.Reader

internal class KotlinTokenStream(
    private val reader: Reader,
    private val onChunk: ((CharArray, Int, Int) -> Unit)? = null,
    internal val importTracker: UnusedImportTracker? = null,
    val kdocBuffer: KDocBuffer? = null,
    private val patternMatcher: TokenPatternMatcher? = null
) {
    companion object {
        private const val BUFFER_SIZE: Int = 16_384

        private val EMPTY_BOOLEANS: BooleanArray = BooleanArray(0)
        private val EMPTY_INTS: IntArray = IntArray(0)

        private val REUSABLE_BUFFER: ThreadLocal<CharArray> = ThreadLocal.withInitial {
            CharArray(BUFFER_SIZE)
        }

        private val REUSABLE_TEXT_BUILDER: ThreadLocal<StringBuilder> = ThreadLocal.withInitial {
            StringBuilder(64)
        }
    }

    internal val buffer: CharArray = REUSABLE_BUFFER.get()
    internal var bufferPos: Int = 0
    internal var bufferLimit: Int = 0
    internal var eofReached: Boolean = false

    internal var currentLine: Int = 1
    internal var currentLineIndent: Int = 0
    internal var currentLineHasTab: Boolean = false
    internal var atLineStart: Boolean = true
    internal var templateDepth: Int = 0
    internal var templateTripleQuoted: BooleanArray = EMPTY_BOOLEANS
    internal var templateDollarCount: IntArray = EMPTY_INTS
    internal var templateBraceDepth: IntArray = EMPTY_INTS
    internal var pendingResumeString: Boolean = false
    internal var pendingResumeTriple: Boolean = false
    internal var pendingResumeDollars: Int = 1

    internal val textBuilder: StringBuilder = REUSABLE_TEXT_BUILDER.get()
    internal var inlineTextStart: Int = -1
    internal var inlineTextLength: Int = 0
    internal var materializedText: String? = ""

    var kind: TokenKind = TokenKind.EOF
        internal set

    internal var lambdaObserver: LambdaMethodReferenceTracker? = null
    internal var extraTokenObserver: TokenObserver? = null

    val text: String
        get() {
            val cached = materializedText
            if (cached != null)
                return cached
            val built = String(buffer, inlineTextStart, inlineTextLength)
            materializedText = built
            return built
        }

    val currentTextLength: Int
        get() =
            materializedText?.length ?: inlineTextLength

    var line: Int = 1
        private set

    var previousLine: Int = 1
        private set

    var hadNewlineBefore: Boolean = false
        internal set

    var hadSpaceBefore: Boolean = false
        internal set

    var lineIndent: Int = 0
        private set

    var lineHasTab: Boolean = false
        private set

    val inStringTemplate: Boolean
        get() =
            templateDepth > 0

    var isBacktickIdentifier: Boolean = false
        internal set

    var tokenIndex: Int = 0
        private set

    var recordIdentifierUsage: Boolean = true

    internal val triviaScanner = KotlinTokenTriviaScanner(this)
    internal val literalScanner = KotlinTokenLiteralScanner(this)
    internal val operatorScanner = KotlinTokenOperatorScanner(this)

    init {
        advance()
    }

    /**
     * Copies the current token's characters into [dest] without allocating a [String].
     *
     * @param dest Reusable destination buffer.
     * @return Number of characters copied, or `-1` if the token exceeds [dest].
     */
    fun copyCurrentText(dest: CharArray): Int {
        val cached = materializedText
        if (cached != null) {
            val len = cached.length
            if (len > dest.size)
                return -1
            cached.toCharArray(dest, 0, 0, len)
            return len
        }
        val len = inlineTextLength
        if (len > dest.size)
            return -1
        System.arraycopy(buffer, inlineTextStart, dest, 0, len)
        return len
    }

    /**
     * Checks whether the current token's text equals [expected] without allocating a [String].
     *
     * @param expected Target string to compare against the current token text.
     * @return True if the current token text matches [expected] exactly.
     */
    fun textEquals(expected: String): Boolean {
        val cached = materializedText
        if (cached != null)
            return cached == expected
        if (inlineTextLength != expected.length)
            return false
        return KotlinKeywordClassifier.matches(buffer, inlineTextStart, expected)
    }

    /**
     * Advances the stream to the next non-trivia Kotlin token.
     *
     * @return The new current [TokenKind].
     */
    fun advance(): TokenKind {
        tokenIndex++
        previousLine = currentLine
        hadNewlineBefore = false
        hadSpaceBefore = false
        isBacktickIdentifier = false

        if (pendingResumeString) {
            pendingResumeString = false
            line = currentLine
            literalScanner.scanStringBody(pendingResumeTriple, pendingResumeDollars)
            notifyTokenObservers()
            return kind
        }

        triviaScanner.skipWhitespaceAndComments()

        val ch = peekChar()
        if (ch < 0) {
            setToken(TokenKind.EOF, "")
            line = currentLine
            return kind
        }

        line = currentLine
        lineIndent = currentLineIndent
        lineHasTab = currentLineHasTab
        atLineStart = false
        if (ch == '}'.code && literalScanner.tryCloseTemplateExpression()) {
            setToken(TokenKind.RBRACE, "}")
            notifyTokenObservers()
            return kind
        }

        if (dispatchToken(ch.toChar())) {
            markUsedImportIfPending()
            notifyTokenObservers()
            return kind
        }

        consumeChar()
        setToken(TokenKind.OPERATOR, "")
        notifyTokenObservers()
        return kind
    }

    /**
     * Marks any matching pending import when the current token is an identifier.
     */
    private fun markUsedImportIfPending() {
        if (!recordIdentifierUsage || kind != TokenKind.IDENTIFIER)
            return
        val tracker = importTracker ?: return
        if (tracker.hasPendingUnused)
            tracker.markUsedFromToken(this)
    }

    /**
     * Feeds the newly read token into active token observers and pattern matchers.
     */
    private fun notifyTokenObservers() {
        if (kind == TokenKind.EOF)
            return
        if (recordIdentifierUsage)
            patternMatcher?.onToken(this)
        lambdaObserver?.onToken(this)
        extraTokenObserver?.onToken(this)
    }

    /**
     * Sets the current token kind and materialized text while clearing any inline buffer slice.
     *
     * @param tokenKind New current [TokenKind].
     * @param tokenText Pre-materialized token text.
     */
    internal fun setToken(tokenKind: TokenKind, tokenText: String) {
        kind = tokenKind
        materializedText = tokenText
        inlineTextStart = -1
        inlineTextLength = 0
    }

    /**
     * Drains any remaining unread chunks from [reader] so [onChunk] observes the entire file.
     *
     * @return Unit once EOF has been reached.
     */
    fun drainRemaining() {
        while (!eofReached) {
            if (bufferPos < bufferLimit)
                bufferPos = bufferLimit
            else
                refillBuffer()
        }
    }

    /**
     * Dispatches a single Kotlin token starting with [ch].
     *
     * @param ch Leading non-trivia character.
     * @return True when [ch] started a recognized token rather than a fallback operator.
     */
    private fun dispatchToken(ch: Char): Boolean {
        if (KotlinKeywordClassifier.isIdentifierStart(ch)) {
            literalScanner.readIdentifierOrKeyword()
            return true
        }
        if (ch == '`') {
            literalScanner.readBacktickIdentifier()
            return true
        }
        if (ch == '"') {
            literalScanner.readStringLiteral(dollarCount = 1)
            return true
        }
        if (ch == '\'') {
            literalScanner.readCharLiteral()
            return true
        }
        if (ch == '$')
            return literalScanner.readDollarOrMultiDollarString()
        if (ch in '0'..'9') {
            literalScanner.readNumberLiteral()
            return true
        }
        return operatorScanner.readPunctuationOrOperator(ch)
    }

    /**
     * Consumes one character while updating [currentLine] across `\n`, `\r`, and `\r\n`.
     */
    internal fun consumeNewlineAware() {
        val ch = consumeChar()
        if (ch == '\n'.code) {
            triviaScanner.advanceNewlineMetrics()
        } else if (ch == '\r'.code) {
            if (peekChar() == '\n'.code)
                consumeChar()
            triviaScanner.advanceNewlineMetrics()
        }
    }

    /**
     * Returns the current unread character code without advancing [bufferPos], or `-1` at EOF.
     *
     * @return Next character code, or `-1` at EOF.
     */
    internal fun peekChar(): Int {
        if (bufferPos >= bufferLimit && !refillBuffer())
            return -1
        return buffer[bufferPos].code
    }

    /**
     * Peeks [lookahead] characters ahead of [bufferPos] without advancing.
     *
     * @param lookahead Zero-based lookahead offset.
     * @return Character code at the lookahead position, or `-1` at EOF.
     */
    internal fun peekCharAt(lookahead: Int): Int {
        ensureAvailable(lookahead + 1)
        val target = bufferPos + lookahead
        return if (target < bufferLimit)
            buffer[target].code
        else
            -1
    }

    /**
     * Consumes and returns the next character code from [buffer], refilling if needed.
     *
     * @return Consumed character code, or `-1` at EOF.
     */
    internal fun consumeChar(): Int {
        if (bufferPos >= bufferLimit && !refillBuffer())
            return -1
        return buffer[bufferPos++].code
    }

    /**
     * Ensures at least [needed] unread characters remain in [buffer] when not at EOF.
     *
     * @param needed Required lookahead character count.
     */
    internal fun ensureAvailable(needed: Int) {
        if (bufferLimit - bufferPos >= needed || eofReached)
            return
        refillBuffer()
    }

    /**
     * Compacts unread characters and refills [buffer] from [reader], forwarding chunks to [onChunk].
     *
     * @return True when unread characters remain in [buffer].
     */
    internal fun refillBuffer(): Boolean {
        if (eofReached)
            return false

        val unread = bufferLimit - bufferPos
        if (unread > 0 && bufferPos > 0)
            System.arraycopy(buffer, bufferPos, buffer, 0, unread)
        bufferPos = 0
        bufferLimit = unread

        val space = buffer.size - bufferLimit
        if (space <= 0)
            return true

        val readCount = reader.read(buffer, bufferLimit, space)
        if (readCount <= 0) {
            eofReached = true
            return bufferLimit > 0
        }

        onChunk?.invoke(buffer, bufferLimit, readCount)
        bufferLimit += readCount
        return true
    }

}
