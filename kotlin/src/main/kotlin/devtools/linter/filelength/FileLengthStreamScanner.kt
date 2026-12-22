package devtools.linter.filelength

import devtools.linter.FileLengthViolation

internal class FileLengthStreamScanner(
    private val displayPath: String,
    private val maxLines: Int,
    private val ignoreComments: Boolean = true,
    private val ignoreBlankLines: Boolean = true
) {
    private var lineCount: Int = 0
    private var blockCommentDepth: Int = 0
    private var inLineComment: Boolean = false
    private var inString: Boolean = false
    private var escapeNext: Boolean = false
    private var lineHasCode: Boolean = false
    private var lineHasNonBlank: Boolean = false
    private var pendingSlash: Boolean = false
    private var pendingStar: Boolean = false
    private var skipLeadingLineFeed: Boolean = false

    /**
     * Feeds the next buffered chunk `buffer[offset until offset + count]` into the scanner.
     *
     * @param buffer Character chunk containing source text.
     * @param offset Inclusive starting index inside [buffer].
     * @param count Number of valid characters starting at [offset].
     */
    fun feed(buffer: CharArray, offset: Int, count: Int) {
        if (count <= 0)
            return

        val limit = offset + count
        var index = offset
        while (index < limit) {
            val ch = buffer[index]
            if (skipLeadingLineFeed) {
                skipLeadingLineFeed = false
                if (ch == '\n') {
                    index++
                    continue
                }
            }
            if (ch == '\n' || ch == '\r') {
                flushLine()
                if (ch == '\r')
                    skipLeadingLineFeed = true
                index++
                continue
            }
            processChar(ch)
            index++
        }
    }

    /**
     * Convenience overload feeding `buffer[0 until count]`.
     *
     * @param buffer Character chunk containing source text.
     * @param count Number of valid characters in [buffer].
     */
    fun feed(buffer: CharArray, count: Int) {
        feed(buffer, offset = 0, count = count)
    }

    /**
     * Finalizes the stream and returns a violation when counted lines exceed [maxLines].
     *
     * @return [FileLengthViolation] when over limit, or null otherwise.
     */
    fun finish(): FileLengthViolation? {
        if (pendingSlash) {
            pendingSlash = false
            markCodeIfNotComment()
        }
        if (pendingStar)
            pendingStar = false
        if (lineHasNonBlank)
            flushLine()
        if (lineCount <= maxLines)
            return null
        return FileLengthViolation(
            path = displayPath,
            lineCount = lineCount,
            maxLines = maxLines,
            codeLinesOnly = ignoreComments
        )
    }

    /**
     * Processes one non-newline character [ch], updating comment, string, and line flags.
     *
     * @param ch Current source character.
     */
    private fun processChar(ch: Char) {
        if (!ch.isWhitespace())
            lineHasNonBlank = true
        if (!ignoreComments || inLineComment)
            return
        if (inString) {
            processStringChar(ch)
            return
        }
        if (blockCommentDepth > 0) {
            processBlockCommentChar(ch)
            return
        }
        processCodeChar(ch)
    }

    /**
     * Tracks escape sequences and closing quotes while inside a string literal.
     *
     * @param ch Current source character.
     */
    private fun processStringChar(ch: Char) {
        lineHasCode = true
        if (escapeNext) {
            escapeNext = false
            return
        }
        if (ch == '\\') {
            escapeNext = true
            return
        }
        if (ch == '"')
            inString = false
    }

    /**
     * Tracks nested Kotlin block comment open and close tokens (`/*` and `*/`).
     *
     * @param ch Current source character.
     */
    private fun processBlockCommentChar(ch: Char) {
        if (pendingStar) {
            pendingStar = false
            if (ch == '/') {
                blockCommentDepth--
                return
            }
        }
        if (pendingSlash) {
            pendingSlash = false
            if (ch == '*') {
                blockCommentDepth++
                return
            }
        }
        if (ch == '*')
            pendingStar = true
        else if (ch == '/')
            pendingSlash = true
    }

    /**
     * Tracks comment starts, string starts, and non-whitespace code characters.
     *
     * @param ch Current source character.
     */
    private fun processCodeChar(ch: Char) {
        if (pendingSlash) {
            pendingSlash = false
            if (ch == '/') {
                inLineComment = true
                return
            }
            if (ch == '*') {
                blockCommentDepth = 1
                return
            }
            lineHasCode = true
        }
        if (ch == '/') {
            pendingSlash = true
            return
        }
        if (ch == '"') {
            inString = true
            lineHasCode = true
            return
        }
        if (!ch.isWhitespace())
            lineHasCode = true
    }

    /**
     * Marks the current line as containing code when a trailing `/` occurs outside comments.
     */
    private fun markCodeIfNotComment() {
        if (blockCommentDepth == 0 && !inLineComment)
            lineHasCode = true
    }

    /**
     * Evaluates and resets per-line flags at a line boundary or EOF.
     */
    private fun flushLine() {
        if (pendingSlash) {
            pendingSlash = false
            markCodeIfNotComment()
        }
        pendingStar = false
        val counted = when {
            ignoreComments -> lineHasCode
            ignoreBlankLines -> lineHasNonBlank
            else -> true
        }
        if (counted)
            lineCount++
        inLineComment = false
        lineHasCode = false
        lineHasNonBlank = false
    }
}
