package devtools.linter.complexity

/**
 * Advances past whitespace, newlines, and comments before the next token.
 */
internal fun KotlinTokenStream.skipWhitespaceAndComments() {
    while (true) {
        skipInlineWhitespace()
        val ch = peekChar()
        if (ch < 0 || !trySkipTriviaChar(ch))
            return
    }
}

/**
 * Fast-scans contiguous inline spaces, tabs, and newlines inside the current buffer chunk.
 */
internal fun KotlinTokenStream.skipInlineWhitespace() {
    while (bufferPos < bufferLimit) {
        when (buffer[bufferPos]) {
            ' ' -> {
                recordHorizontalTrivia(' '.code)
                bufferPos++
            }
            '\t' -> {
                recordHorizontalTrivia('\t'.code)
                bufferPos++
            }
            '\u000C' -> {
                hadSpaceBefore = true
                bufferPos++
            }
            '\n' -> {
                hadNewlineBefore = true
                hadSpaceBefore = true
                bufferPos++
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
internal fun KotlinTokenStream.recordHorizontalTrivia(ch: Int) {
    hadSpaceBefore = true
    if (!atLineStart)
        return
    if (ch == ' '.code) {
        currentLineIndent++
    } else if (ch == '\t'.code) {
        currentLineHasTab = true
        currentLineIndent += 4
    }
}

/**
 * Resets start-of-line indentation tracking when advancing to a new source line.
 */
internal fun KotlinTokenStream.advanceNewlineMetrics() {
    currentLine++
    atLineStart = true
    currentLineIndent = 0
    currentLineHasTab = false
}

/**
 * Consumes one whitespace, newline, or comment trivia sequence starting at [ch].
 *
 * @param ch Next character code in the stream.
 * @return True if trivia was consumed.
 */
internal fun KotlinTokenStream.trySkipTriviaChar(ch: Int): Boolean {
    if (ch == ' '.code || ch == '\t'.code || ch == '\u000C'.code) {
        recordHorizontalTrivia(ch)
        consumeChar()
        return true
    }
    if (ch == '\n'.code || ch == '\r'.code) {
        skipNewlineTrivia(ch)
        return true
    }
    if (ch == '/'.code && trySkipComment()) {
        hadSpaceBefore = true
        return true
    }
    return false
}

/**
 * Consumes a `\n`, `\r`, or `\r\n` newline sequence and increments line tracking.
 *
 * @param ch Leading `\n` or `\r` character code.
 */
internal fun KotlinTokenStream.skipNewlineTrivia(ch: Int) {
    hadNewlineBefore = true
    hadSpaceBefore = true
    consumeChar()
    if (ch == '\r'.code && peekChar() == '\n'.code)
        consumeChar()
    advanceNewlineMetrics()
}

/**
 * Skips a single-line or nested block/KDoc comment if present.
 *
 * @return True when a comment was matched and skipped.
 */
internal fun KotlinTokenStream.trySkipComment(): Boolean {
    val next = peekCharAt(1)
    if (next == '/'.code) {
        atLineStart = false
        consumeChar()
        consumeChar()
        skipLineComment()
        return true
    }
    if (next == '*'.code) {
        atLineStart = false
        consumeChar()
        consumeChar()
        val isKDoc = peekChar() == '*'.code && peekCharAt(1) != '/'.code
        skipNestedBlockComment(isKDoc)
        return true
    }
    return false
}

/**
 * Advances through a `//` single-line comment until the next line break or EOF.
 */
internal fun KotlinTokenStream.skipLineComment() {
    while (true) {
        while (bufferPos < bufferLimit) {
            val ch = buffer[bufferPos]
            if (ch == '\n' || ch == '\r')
                return
            bufferPos++
        }
        if (!refillBuffer())
            return
    }
}

/**
 * Skips a nested block comment while optionally capturing KDoc tags and references.
 *
 * @param isKDoc True when the block is a non-empty KDoc comment.
 */
internal fun KotlinTokenStream.skipNestedBlockComment(isKDoc: Boolean) {
    val tracker = importTracker
    val trackKDocRefs = isKDoc && tracker != null && tracker.hasPendingUnused
    val captureKDoc = isKDoc && kdocBuffer != null
    if (captureKDoc) {
        consumeChar()
        kdocBuffer.beginKDoc(tokenIndex)
    }

    var depth = 1
    while (depth > 0) {
        val ch = consumeChar()
        if (ch < 0)
            break
        depth = stepBlockCommentChar(ch, depth, captureKDoc, trackKDocRefs)
    }
    if (captureKDoc)
        kdocBuffer.flushLine()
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
internal fun KotlinTokenStream.stepBlockCommentChar(
    ch: Int,
    depth: Int,
    captureKDoc: Boolean,
    trackKDocRefs: Boolean
): Int {
    if (ch == '\n'.code || ch == '\r'.code) {
        handleCommentNewline(ch)
        if (captureKDoc)
            kdocBuffer?.flushLine()
        return depth
    }
    if (ch == '/'.code && peekChar() == '*'.code) {
        consumeChar()
        return depth + 1
    }
    if (ch == '*'.code && peekChar() == '/'.code) {
        consumeChar()
        return depth - 1
    }
    if (captureKDoc)
        kdocBuffer?.appendChar(ch.toChar())
    if (trackKDocRefs && (ch == '['.code || ch == '@'.code))
        scanKDocReference(ch, captureKDoc)
    return depth
}

/**
 * Advances past a line break inside a block comment and updates [currentLine].
 *
 * @param ch Leading `\n` or `\r` character code.
 */
internal fun KotlinTokenStream.handleCommentNewline(ch: Int) {
    hadNewlineBefore = true
    if (ch == '\r'.code && peekChar() == '\n'.code)
        consumeChar()
    advanceNewlineMetrics()
}

/**
 * Inspects `[Ident]` or `@see Ident` references in KDoc to mark referenced imports as used.
 *
 * @param trigger Character code that opened the reference (`[` or `@`).
 * @param captureKDoc Whether characters should also be echoed to [kdocBuffer].
 */
internal fun KotlinTokenStream.scanKDocReference(trigger: Int, captureKDoc: Boolean) {
    if (trigger == '@'.code) {
        val tagStart = bufferPos
        if (bufferPos + 3 >= bufferLimit || !KotlinKeywordClassifier.matches(buffer, tagStart, "see"))
            return
        advanceKDocChars(3, captureKDoc)
        skipKDocSpaces(captureKDoc)
        if (peekChar() == '['.code) {
            consumeChar()
            if (captureKDoc)
                kdocBuffer?.appendChar('[')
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
internal fun KotlinTokenStream.advanceKDocChars(count: Int, captureKDoc: Boolean) {
    repeat(count) {
        val ch = consumeChar()
        if (captureKDoc && ch >= 0)
            kdocBuffer?.appendChar(ch.toChar())
    }
}

/**
 * Consumes horizontal whitespace inside a KDoc block while echoing to [kdocBuffer].
 *
 * @param captureKDoc Whether spaces should be forwarded to [kdocBuffer].
 */
internal fun KotlinTokenStream.skipKDocSpaces(captureKDoc: Boolean) {
    while (bufferPos < bufferLimit && (buffer[bufferPos] == ' ' || buffer[bufferPos] == '\t')) {
        val ch = buffer[bufferPos++]
        if (captureKDoc)
            kdocBuffer?.appendChar(ch)
    }
}

/**
 * Reads an identifier inside KDoc or a string template and marks matching imports as used.
 *
 * @param captureKDoc Whether to forward characters to [kdocBuffer].
 */
internal fun KotlinTokenStream.emitAuxiliaryIdentifier(captureKDoc: Boolean) {
    val tracker = importTracker ?: return
    if (!tracker.hasPendingUnused)
        return
    val first = peekChar()
    if (first < 0 || !KotlinKeywordClassifier.isIdentifierStart(first.toChar()))
        return
    val start = bufferPos
    while (bufferPos < bufferLimit && KotlinKeywordClassifier.isIdentifierPart(buffer[bufferPos])) {
        val ch = buffer[bufferPos++]
        if (captureKDoc)
            kdocBuffer?.appendChar(ch)
    }
    if (bufferPos > start)
        tracker.markUsedFromChars(buffer, start, bufferPos - start)
}
