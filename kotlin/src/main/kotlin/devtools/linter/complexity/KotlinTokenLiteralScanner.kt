package devtools.linter.complexity

internal class KotlinTokenLiteralScanner(private val stream: KotlinTokenStream) {
    /**
     * Reads an unquoted identifier or keyword, slicing inline when contained in the active chunk.
     */
    fun readIdentifierOrKeyword() {
        val fastStart = stream.bufferPos
        while (
            stream.bufferPos < stream.bufferLimit &&
            KotlinKeywordClassifier.isIdentifierPart(stream.buffer[stream.bufferPos])
        )
            stream.bufferPos++

        if (stream.bufferPos < stream.bufferLimit || stream.eofReached) {
            emitInlineIdentifier(fastStart, stream.bufferPos - fastStart)
            return
        }
        emitSpanningIdentifier(fastStart)
    }

    /**
     * Emits an identifier or keyword directly from `buffer[start until start + length]` with zero allocation.
     *
     * @param start Inclusive start index in [buffer].
     * @param length Identifier character length.
     */
    private fun emitInlineIdentifier(start: Int, length: Int) {
        val matched = KotlinKeywordClassifier.classifyKeywordChars(stream.buffer, start, length)
        stream.kind = matched
        if (matched == TokenKind.IDENTIFIER || KotlinKeywordClassifier.isSoftKeyword(matched)) {
            stream.inlineTextStart = start
            stream.inlineTextLength = length
            stream.materializedText = null
        } else {
            stream.inlineTextStart = -1
            stream.inlineTextLength = 0
            stream.materializedText = ""
        }
    }

    /**
     * Reads an identifier spanning a buffer refill boundary into [textBuilder].
     *
     * @param fastStart Start index of the prefix already scanned in [buffer].
     */
    private fun emitSpanningIdentifier(fastStart: Int) {
        stream.textBuilder.setLength(0)
        stream.textBuilder.appendRange(stream.buffer, fastStart, stream.bufferPos)
        while (true) {
            val ch = stream.peekChar()
            if (ch < 0 || !KotlinKeywordClassifier.isIdentifierPart(ch.toChar()))
                break
            val next = stream.consumeChar()
            stream.textBuilder.append(next.toChar())
        }
        val word = stream.textBuilder.toString()
        val matched = KotlinKeywordClassifier.classifyKeyword(word)
        val tokenText = if (matched == TokenKind.IDENTIFIER || KotlinKeywordClassifier.isSoftKeyword(matched))
            word
        else
            ""
        stream.setToken(matched, tokenText)
    }

    /**
     * Reads a backtick-escaped identifier (such as test method sentence names).
     */
    fun readBacktickIdentifier() {
        stream.consumeChar()
        stream.textBuilder.setLength(0)
        while (true) {
            val ch = stream.consumeChar()
            if (ch < 0 || ch == '`'.code)
                break
            if (ch == '\n'.code)
                stream.triviaScanner.advanceNewlineMetrics()
            stream.textBuilder.append(ch.toChar())
        }
        stream.isBacktickIdentifier = true
        stream.setToken(TokenKind.IDENTIFIER, stream.textBuilder.toString())
    }

    /**
     * Consumes a Kotlin character literal token.
     */
    fun readCharLiteral() {
        stream.consumeChar()
        while (true) {
            val ch = stream.consumeChar()
            if (ch < 0 || ch == '\''.code || ch == '\n'.code)
                break
            if (ch == '\\'.code)
                stream.consumeChar()
        }
        stream.setToken(TokenKind.LITERAL, "")
    }

    /**
     * Dispatches a Kotlin multi-dollar string literal or falls back to a single operator token.
     *
     * @return True once the token has been emitted.
     */
    fun readDollarOrMultiDollarString(): Boolean {
        var dollars = 0
        while (stream.peekCharAt(dollars) == '$'.code)
            dollars++
        if (stream.peekCharAt(dollars) != '"'.code) {
            stream.consumeChar()
            stream.setToken(TokenKind.OPERATOR, "")
            return true
        }
        repeat(dollars) { stream.consumeChar() }
        readStringLiteral(dollarCount = dollars)
        return true
    }

    /**
     * Opens a standard or triple-quoted Kotlin string literal with [dollarCount] interpolation prefix.
     *
     * @param dollarCount Interpolation dollar prefix length (`1` for standard strings).
     */
    fun readStringLiteral(dollarCount: Int) {
        val isTriple = stream.peekCharAt(1) == '"'.code && stream.peekCharAt(2) == '"'.code
        stream.consumeChar()
        if (isTriple) {
            stream.consumeChar()
            stream.consumeChar()
        }
        scanStringBody(isTriple, dollarCount)
    }

    /**
     * Scans characters inside a string literal until closing quotes or `${` interpolation start.
     *
     * @param isTriple True when inside a triple-quoted string.
     * @param dollarCount Number of `$` characters required to open interpolation.
     */
    fun scanStringBody(isTriple: Boolean, dollarCount: Int) {
        while (true) {
            val ch = stream.peekChar()
            if (ch < 0) {
                finishLiteralToken()
                return
            }
            if (ch == '$'.code) {
                if (tryEnterTemplateExpression(isTriple, dollarCount)) {
                    stream.setToken(TokenKind.TEMPLATE_START, $$"${")
                    return
                }
                if (tryRecordSimpleTemplateIdentifier(dollarCount))
                    continue
            }
            if (stepStringChar(ch, isTriple))
                return
        }
    }

    /**
     * Consumes one character or closing quote sequence inside a string literal.
     *
     * @param ch Current character code.
     * @param isTriple True when inside a triple-quoted string.
     * @return True when the string literal closed and emitted [TokenKind.LITERAL].
     */
    private fun stepStringChar(ch: Int, isTriple: Boolean): Boolean {
        if (isTriple) {
            if (tryCloseTripleString()) {
                finishLiteralToken()
                return true
            }
            stream.consumeNewlineAware()
            return false
        }
        if (ch == '"'.code) {
            stream.consumeChar()
            finishLiteralToken()
            return true
        }
        if (ch == '\\'.code) {
            stream.consumeChar()
            if (stream.peekChar() >= 0)
                stream.consumeNewlineAware()
            return false
        }
        stream.consumeNewlineAware()
        return false
    }

    /**
     * Emits a completed literal token.
     */
    private fun finishLiteralToken() {
        stream.setToken(TokenKind.LITERAL, "")
    }

    /**
     * Checks for `${` (with [dollarCount] `$` signs) and pushes a template frame if matched.
     *
     * @param isTriple True when inside a triple-quoted string.
     * @param dollarCount Dollar prefix count required for interpolation.
     * @return True when an interpolated expression block was entered.
     */
    private fun tryEnterTemplateExpression(isTriple: Boolean, dollarCount: Int): Boolean {
        var matched = 0
        while (matched < dollarCount && stream.peekCharAt(matched) == '$'.code)
            matched++
        if (matched != dollarCount || stream.peekCharAt(dollarCount) != '{'.code)
            return false

        repeat(dollarCount + 1) { stream.consumeChar() }
        pushTemplateFrame(isTriple, dollarCount)
        return true
    }

    /**
     * Records a simple `$ident` template reference against [importTracker] when matched.
     *
     * @param dollarCount Dollar prefix count required for interpolation.
     * @return True when a `$ident` interpolation reference was consumed.
     */
    private fun tryRecordSimpleTemplateIdentifier(dollarCount: Int): Boolean {
        val tracker = stream.importTracker ?: return false
        if (!tracker.hasPendingUnused)
            return false
        var matched = 0
        while (matched < dollarCount && stream.peekCharAt(matched) == '$'.code)
            matched++
        if (matched != dollarCount)
            return false

        val next = stream.peekCharAt(dollarCount)
        if (next < 0 || !KotlinKeywordClassifier.isIdentifierStart(next.toChar()))
            return false

        repeat(dollarCount) { stream.consumeChar() }
        val start = stream.bufferPos
        while (
            stream.bufferPos < stream.bufferLimit &&
            KotlinKeywordClassifier.isIdentifierPart(stream.buffer[stream.bufferPos])
        )
            stream.bufferPos++
        if (stream.bufferPos > start)
            tracker.markUsedFromChars(stream.buffer, start, stream.bufferPos - start)
        return true
    }

    /**
     * Consumes closing `"""` (and any adjacent extra quotes) at the end of a raw string.
     *
     * @return True when a closing triple-quote sequence was consumed.
     */
    private fun tryCloseTripleString(): Boolean {
        if (stream.peekChar() != '"'.code || stream.peekCharAt(1) != '"'.code || stream.peekCharAt(2) != '"'.code)
            return false
        var quotes = 0
        while (stream.peekChar() == '"'.code) {
            stream.consumeChar()
            quotes++
        }
        return quotes >= 3
    }

    /**
     * Closes the innermost string template expression when `}` matches depth 0 inside it.
     *
     * @return True when the stream should resume scanning the enclosing string after `}`.
     */
    fun tryCloseTemplateExpression(): Boolean {
        if (stream.templateDepth == 0)
            return false

        val top = stream.templateDepth - 1
        if (stream.templateBraceDepth[top] > 0)
            return false

        stream.consumeChar()
        stream.pendingResumeTriple = stream.templateTripleQuoted[top]
        stream.pendingResumeDollars = stream.templateDollarCount[top]
        stream.pendingResumeString = true
        stream.templateDepth--
        return true
    }

    /**
     * Pushes a string template state frame onto the dynamically resized stack arrays.
     *
     * @param isTriple True when the template belongs to a triple-quoted string.
     * @param dollarCount Number of `$` prefixes for this string literal.
     */
    private fun pushTemplateFrame(isTriple: Boolean, dollarCount: Int) {
        if (stream.templateDepth == stream.templateBraceDepth.size) {
            val newSize = if (stream.templateBraceDepth.isEmpty())
                8
            else
                stream.templateBraceDepth.size * 2
            stream.templateTripleQuoted = stream.templateTripleQuoted.copyOf(newSize)
            stream.templateDollarCount = stream.templateDollarCount.copyOf(newSize)
            stream.templateBraceDepth = stream.templateBraceDepth.copyOf(newSize)
        }
        stream.templateTripleQuoted[stream.templateDepth] = isTriple
        stream.templateDollarCount[stream.templateDepth] = dollarCount
        stream.templateBraceDepth[stream.templateDepth] = 0
        stream.templateDepth++
    }

    /**
     * Consumes an integer, hex, binary, or float literal prefix without decimal dot handling.
     */
    fun readNumberLiteral() {
        while (true) {
            val ch = stream.peekChar()
            if (ch < 0 || !isNumberLiteralChar(ch.toChar()))
                break
            stream.consumeChar()
        }
        stream.setToken(TokenKind.LITERAL, "")
    }

    /**
     * Returns whether [c] may continue a numeric literal token.
     *
     * @param c Character to test.
     * @return True for ASCII digits, letters (suffixes/hex), or underscores.
     */
    private fun isNumberLiteralChar(c: Char): Boolean =
        c in '0'..'9' ||
            c in 'a'..'z' ||
            c in 'A'..'Z' ||
            c == '_'
}
