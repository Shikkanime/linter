package devtools.linter.complexity

internal class KotlinTokenOperatorScanner(private val stream: KotlinTokenStream) {
    /**
     * Dispatches punctuation and multi-character operators starting at [ch].
     *
     * @param ch Current punctuation or operator character.
     * @return True when [ch] matched a known punctuation or operator token.
     */
    fun readPunctuationOrOperator(ch: Char): Boolean {
        return when (ch) {
            '{' -> emitBraceOpen()
            '}' -> emitBraceClose()
            '(' -> emitSingle(TokenKind.LPAREN)
            ')' -> emitSingle(TokenKind.RPAREN)
            '[' -> emitSingle(TokenKind.LBRACKET)
            ']' -> emitSingle(TokenKind.RBRACKET)
            ';' -> emitSingle(TokenKind.SEMICOLON)
            ',' -> emitSingle(TokenKind.COMMA)
            '@' -> emitSingle(TokenKind.AT)
            '<' -> emitRelational(TokenKind.LT)
            '>' -> emitRelational(TokenKind.GT)
            ':' -> emitColon()
            '=' -> emitEquals()
            '-' -> emitDash()
            '&' -> emitLogical('&', TokenKind.ANDAND)
            '|' -> emitLogical('|', TokenKind.OROR)
            '.' -> emitDot()
            '?' -> emitQuestion()
            '!' -> emitBang()
            else -> false
        }
    }

    /**
     * Emits `{` and increments any active string-template brace nesting depth.
     *
     * @return Always true.
     */
    private fun emitBraceOpen(): Boolean {
        stream.consumeChar()
        if (stream.templateDepth > 0)
            stream.templateBraceDepth[stream.templateDepth - 1]++
        stream.setToken(TokenKind.LBRACE, "{")
        return true
    }

    /**
     * Emits `}` and decrements any active string-template brace nesting depth.
     *
     * @return Always true.
     */
    private fun emitBraceClose(): Boolean {
        stream.consumeChar()
        if (stream.templateDepth > 0 && stream.templateBraceDepth[stream.templateDepth - 1] > 0)
            stream.templateBraceDepth[stream.templateDepth - 1]--
        stream.setToken(TokenKind.RBRACE, "}")
        return true
    }

    /**
     * Consumes one character and emits [tokenKind].
     *
     * @param tokenKind Token kind to emit.
     * @return Always true.
     */
    private fun emitSingle(tokenKind: TokenKind): Boolean {
        stream.consumeChar()
        stream.setToken(tokenKind, "")
        return true
    }

    /**
     * Emits `<`, `>`, `<=`, or `>=` depending on the following character.
     *
     * @param singleKind Token kind for standalone `<` or `>`.
     * @return Always true.
     */
    private fun emitRelational(singleKind: TokenKind): Boolean {
        stream.consumeChar()
        if (stream.peekChar() == '='.code) {
            stream.consumeChar()
            stream.setToken(TokenKind.OPERATOR, "")
            return true
        }
        stream.setToken(singleKind, "")
        return true
    }

    /**
     * Emits `:` or `::`.
     *
     * @return Always true.
     */
    private fun emitColon(): Boolean {
        stream.consumeChar()
        val resolved = if (stream.peekChar() == ':'.code) {
            stream.consumeChar()
            TokenKind.DOUBLE_COLON
        } else {
            TokenKind.COLON
        }
        stream.setToken(resolved, "")
        return true
    }

    /**
     * Emits `=`, `==`, or `===`.
     *
     * @return Always true.
     */
    private fun emitEquals(): Boolean {
        stream.consumeChar()
        val resolved = if (stream.peekChar() == '='.code) {
            stream.consumeChar()
            if (stream.peekChar() == '='.code)
                stream.consumeChar()
            TokenKind.OPERATOR
        } else {
            TokenKind.EQ
        }
        stream.setToken(resolved, "")
        return true
    }

    /**
     * Emits `->` or `-` operator token.
     *
     * @return Always true.
     */
    private fun emitDash(): Boolean {
        stream.consumeChar()
        val resolved = if (stream.peekChar() == '>'.code) {
            stream.consumeChar()
            TokenKind.ARROW
        } else {
            TokenKind.OPERATOR
        }
        stream.setToken(resolved, "")
        return true
    }

    /**
     * Emits `&&` / `||` or single `&` / `|` operator token.
     *
     * @param expected Repeated operator character (`&` or `|`).
     * @param doubleKind Token kind for the doubled logical operator.
     * @return Always true.
     */
    private fun emitLogical(expected: Char, doubleKind: TokenKind): Boolean {
        stream.consumeChar()
        val resolved = if (stream.peekChar() == expected.code) {
            stream.consumeChar()
            doubleKind
        } else {
            TokenKind.OPERATOR
        }
        stream.setToken(resolved, "")
        return true
    }

    /**
     * Emits `.` or `..` range operator token.
     *
     * @return Always true.
     */
    private fun emitDot(): Boolean {
        stream.consumeChar()
        val resolved = if (stream.peekChar() == '.'.code) {
            stream.consumeChar()
            TokenKind.OPERATOR
        } else {
            TokenKind.DOT
        }
        stream.setToken(resolved, "")
        return true
    }

    /**
     * Emits `?.`, `?:`, or standalone `?`.
     *
     * @return Always true.
     */
    private fun emitQuestion(): Boolean {
        stream.consumeChar()
        val resolved = if (stream.peekChar() == '.'.code) {
            stream.consumeChar()
            TokenKind.SAFE_DOT
        } else if (stream.peekChar() == ':'.code) {
            stream.consumeChar()
            TokenKind.OPERATOR
        } else {
            TokenKind.QUESTION
        }
        stream.setToken(resolved, "")
        return true
    }

    /**
     * Emits `!=`, `!==`, `!!`, or standalone `!`.
     *
     * @return Always true.
     */
    private fun emitBang(): Boolean {
        stream.consumeChar()
        var tokenText = ""
        val resolved = if (stream.peekChar() == '='.code) {
            stream.consumeChar()
            tokenText = if (stream.peekChar() == '='.code) {
                stream.consumeChar()
                "!=="
            } else {
                "!="
            }
            TokenKind.OPERATOR
        } else if (stream.peekChar() == '!'.code) {
            stream.consumeChar()
            TokenKind.DOUBLE_BANG
        } else {
            TokenKind.BANG
        }
        stream.setToken(resolved, tokenText)
        return true
    }
}
