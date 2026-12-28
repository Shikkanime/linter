package devtools.linter.complexity

internal class KotlinTokenTriviaScanner(private val stream: KotlinTokenStream) {
    /**
     * Advances past whitespace, newlines, and comments before the next token.
     */
    fun skipWhitespaceAndComments() {
        while (true) {
            skipInlineWhitespace()
            val ch = stream.peekChar()
            if (ch < 0 || !trySkipTriviaChar(ch))
                return
        }
    }

    /**
     * Fast-scans contiguous inline spaces, tabs, and newlines inside the current buffer chunk.
     */
    private fun skipInlineWhitespace() {
        while (stream.bufferPos < stream.bufferLimit) {
            when (stream.buffer[stream.bufferPos]) {
                ' ' -> {
                    recordHorizontalTrivia(' '.code)
                    stream.bufferPos++
                }
                '\t' -> {
                    recordHorizontalTrivia('\t'.code)
                    stream.bufferPos++
                }
                '\u000C' -> {
                    stream.hadSpaceBefore = true
                    stream.bufferPos++
                }
                '\n' -> {
                    stream.hadNewlineBefore = true
                    stream.hadSpaceBefore = true
                    stream.bufferPos++
                    advanceNewlineMetrics()
                }
                else -> return
            }
        }
    }

    /**
     * Records leading spaces or tabs at the start of a source line and marks space trivia.
     *
     * @param ch Whitespace character code (`' '` or `'\t'`).
     */
    private fun recordHorizontalTrivia(ch: Int) {
        stream.hadSpaceBefore = true
        if (!stream.atLineStart)
            return
        if (ch == ' '.code) {
            stream.currentLineIndent++
        } else if (ch == '\t'.code) {
            stream.currentLineHasTab = true
            stream.currentLineIndent += 4
        }
    }

    /**
     * Resets start-of-line indentation tracking when advancing to a new source line.
     */
    fun advanceNewlineMetrics() {
        stream.currentLine++
        stream.atLineStart = true
        stream.currentLineIndent = 0
        stream.currentLineHasTab = false
    }

    /**
     * Consumes one whitespace, newline, or comment trivia sequence starting at [ch].
     *
     * @param ch Next character code in the stream.
     * @return True if trivia was consumed.
     */
    private fun trySkipTriviaChar(ch: Int): Boolean {
        if (ch == ' '.code || ch == '\t'.code || ch == '\u000C'.code) {
            recordHorizontalTrivia(ch)
            stream.consumeChar()
            return true
        }
        if (ch == '\n'.code || ch == '\r'.code) {
            skipNewlineTrivia(ch)
            return true
        }
        if (ch == '/'.code && trySkipComment()) {
            stream.hadSpaceBefore = true
            return true
        }
        return false
    }

    /**
     * Consumes a `\n`, `\r`, or `\r\n` newline sequence and increments line tracking.
     *
     * @param ch Leading `\n` or `\r` character code.
     */
    private fun skipNewlineTrivia(ch: Int) {
        stream.hadNewlineBefore = true
        stream.hadSpaceBefore = true
        stream.consumeChar()
        if (ch == '\r'.code && stream.peekChar() == '\n'.code)
            stream.consumeChar()
        advanceNewlineMetrics()
    }

    /**
     * Skips a single-line or nested block/KDoc comment if present.
     *
     * @return True when a comment was matched and skipped.
     */
    private fun trySkipComment(): Boolean {
        val next = stream.peekCharAt(1)
        if (next == '/'.code) {
            stream.atLineStart = false
            stream.consumeChar()
            stream.consumeChar()
            skipLineComment()
            return true
        }
        if (next == '*'.code) {
            stream.atLineStart = false
            stream.consumeChar()
            stream.consumeChar()
            val isKDoc = stream.peekChar() == '*'.code && stream.peekCharAt(1) != '/'.code
            skipNestedBlockComment(isKDoc)
            return true
        }
        return false
    }

    /**
     * Advances through a `//` single-line comment until the next line break or EOF.
     */
    private fun skipLineComment() {
        while (true) {
            while (stream.bufferPos < stream.bufferLimit) {
                val ch = stream.buffer[stream.bufferPos]
                if (ch == '\n' || ch == '\r')
                    return
                stream.bufferPos++
            }
            if (!stream.refillBuffer())
                return
        }
    }

    /**
     * Skips a nested block comment while optionally capturing KDoc tags and references.
     *
     * @param isKDoc True when the block is a non-empty KDoc comment.
     */
    private fun skipNestedBlockComment(isKDoc: Boolean) {
        val tracker = stream.importTracker
        val trackKDocRefs = isKDoc && tracker != null && tracker.hasPendingUnused
        val captureKDoc = isKDoc && stream.kdocBuffer != null
        if (captureKDoc) {
            stream.consumeChar()
            stream.kdocBuffer.beginKDoc(stream.tokenIndex)
        }

        var depth = 1
        while (depth > 0) {
            val ch = stream.consumeChar()
            if (ch < 0)
                break
            depth = stepBlockCommentChar(ch, depth, captureKDoc, trackKDocRefs)
        }
        if (captureKDoc)
            stream.kdocBuffer.flushLine()
    }

    /**
     * Processes one character inside a block comment and returns the updated nesting depth.
     *
     * @param ch Current character code.
     * @param depth Current block-comment nesting depth.
     * @param captureKDoc Whether to record lines into [kdocBuffer].
     * @param trackKDocRefs Whether to scan `[Ident]` and `@see` references for imports.
     * @return Updated comment nesting depth.
     */
    private fun stepBlockCommentChar(
        ch: Int,
        depth: Int,
        captureKDoc: Boolean,
        trackKDocRefs: Boolean
    ): Int {
        if (ch == '\n'.code || ch == '\r'.code) {
            handleCommentNewline(ch)
            if (captureKDoc)
                stream.kdocBuffer?.flushLine()
            return depth
        }
        if (ch == '/'.code && stream.peekChar() == '*'.code) {
            stream.consumeChar()
            return depth + 1
        }
        if (ch == '*'.code && stream.peekChar() == '/'.code) {
            stream.consumeChar()
            return depth - 1
        }
        if (captureKDoc)
            stream.kdocBuffer?.appendChar(ch.toChar())
        if (trackKDocRefs && (ch == '['.code || ch == '@'.code))
            scanKDocReference(ch, captureKDoc)
        return depth
    }

    /**
     * Advances past a line break inside a block comment and updates [currentLine].
     *
     * @param ch Leading `\n` or `\r` character code.
     */
    private fun handleCommentNewline(ch: Int) {
        stream.hadNewlineBefore = true
        if (ch == '\r'.code && stream.peekChar() == '\n'.code)
            stream.consumeChar()
        advanceNewlineMetrics()
    }

    /**
     * Inspects `[Ident]` or `@see Ident` references in KDoc to mark referenced imports as used.
     *
     * @param trigger Character code that opened the reference (`[` or `@`).
     * @param captureKDoc Whether characters should also be echoed to [kdocBuffer].
     */
    private fun scanKDocReference(trigger: Int, captureKDoc: Boolean) {
        if (trigger == '@'.code) {
            val tagStart = stream.bufferPos
            if (
            stream.bufferPos + 3 >= stream.bufferLimit ||
            !KotlinKeywordClassifier.matches(stream.buffer, tagStart, "see")
        )
                return
            advanceKDocChars(3, captureKDoc)
            skipKDocSpaces(captureKDoc)
            if (stream.peekChar() == '['.code) {
                stream.consumeChar()
                if (captureKDoc)
                    stream.kdocBuffer?.appendChar('[')
            }
            emitAuxiliaryIdentifier(captureKDoc)
            return
        }
        emitAuxiliaryIdentifier(captureKDoc)
    }

    /**
     * Consumes [count] characters inside a KDoc block while echoing them to [kdocBuffer].
     *
     * @param count Number of characters to advance.
     * @param captureKDoc Whether to forward each character to [kdocBuffer].
     */
    private fun advanceKDocChars(count: Int, captureKDoc: Boolean) {
        repeat(count) {
            val ch = stream.consumeChar()
            if (captureKDoc && ch >= 0)
                stream.kdocBuffer?.appendChar(ch.toChar())
        }
    }

    /**
     * Consumes horizontal whitespace inside a KDoc block while echoing to [kdocBuffer].
     *
     * @param captureKDoc Whether spaces should be forwarded to [kdocBuffer].
     */
    private fun skipKDocSpaces(captureKDoc: Boolean) {
        while (
            stream.bufferPos < stream.bufferLimit &&
            (stream.buffer[stream.bufferPos] == ' ' || stream.buffer[stream.bufferPos] == '\t')
        ) {
            val ch = stream.buffer[stream.bufferPos++]
            if (captureKDoc)
                stream.kdocBuffer?.appendChar(ch)
        }
    }

    /**
     * Reads an identifier inside KDoc or a string template and marks matching imports as used.
     *
     * @param captureKDoc Whether to forward characters to [kdocBuffer].
     */
    private fun emitAuxiliaryIdentifier(captureKDoc: Boolean) {
        val tracker = stream.importTracker ?: return
        if (!tracker.hasPendingUnused)
            return
        val first = stream.peekChar()
        if (first < 0 || !KotlinKeywordClassifier.isIdentifierStart(first.toChar()))
            return
        val start = stream.bufferPos
        while (
            stream.bufferPos < stream.bufferLimit &&
            KotlinKeywordClassifier.isIdentifierPart(stream.buffer[stream.bufferPos])
        ) {
            val ch = stream.buffer[stream.bufferPos++]
            if (captureKDoc)
                stream.kdocBuffer?.appendChar(ch)
        }
        if (stream.bufferPos > start)
            tracker.markUsedFromChars(stream.buffer, start, stream.bufferPos - start)
    }
}
