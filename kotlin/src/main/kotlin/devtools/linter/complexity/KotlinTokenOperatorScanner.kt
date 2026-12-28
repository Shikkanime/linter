package devtools.linter.complexity

/**
 * Dispatches punctuation and multi-character operators starting at [ch].
 *
 * @param ch Current punctuation or operator character.
 * @return True when [ch] matched a known punctuation or operator token.
 */
internal fun KotlinTokenStream.readPunctuationOrOperator(ch: Char): Boolean {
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
internal fun KotlinTokenStream.emitBraceOpen(): Boolean {
    consumeChar()
    if (templateDepth > 0)
        templateBraceDepth[templateDepth - 1]++
    setToken(TokenKind.LBRACE, "{")
    return true
}

/**
 * Emits `}` and decrements any active string-template brace nesting depth.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitBraceClose(): Boolean {
    consumeChar()
    if (templateDepth > 0 && templateBraceDepth[templateDepth - 1] > 0)
        templateBraceDepth[templateDepth - 1]--
    setToken(TokenKind.RBRACE, "}")
    return true
}

/**
 * Consumes one character and emits [tokenKind].
 *
 * @param tokenKind Token kind to emit.
 * @return Always true.
 */
internal fun KotlinTokenStream.emitSingle(tokenKind: TokenKind): Boolean {
    consumeChar()
    setToken(tokenKind, "")
    return true
}

/**
 * Emits `<`, `>`, `<=`, or `>=` depending on the following character.
 *
 * @param singleKind Token kind for standalone `<` or `>`.
 * @return Always true.
 */
internal fun KotlinTokenStream.emitRelational(singleKind: TokenKind): Boolean {
    consumeChar()
    if (peekChar() == '='.code) {
        consumeChar()
        setToken(TokenKind.OPERATOR, "")
        return true
    }
    setToken(singleKind, "")
    return true
}

/**
 * Emits `:` or `::`.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitColon(): Boolean {
    consumeChar()
    val resolved = if (peekChar() == ':'.code) {
        consumeChar()
        TokenKind.DOUBLE_COLON
    } else {
        TokenKind.COLON
    }
    setToken(resolved, "")
    return true
}

/**
 * Emits `=`, `==`, or `===`.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitEquals(): Boolean {
    consumeChar()
    val resolved = if (peekChar() == '='.code) {
        consumeChar()
        if (peekChar() == '='.code)
            consumeChar()
        TokenKind.OPERATOR
    } else {
        TokenKind.EQ
    }
    setToken(resolved, "")
    return true
}

/**
 * Emits `->` or `-` operator token.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitDash(): Boolean {
    consumeChar()
    val resolved = if (peekChar() == '>'.code) {
        consumeChar()
        TokenKind.ARROW
    } else {
        TokenKind.OPERATOR
    }
    setToken(resolved, "")
    return true
}

/**
 * Emits `&&` / `||` or single `&` / `|` operator token.
 *
 * @param expected Repeated operator character (`&` or `|`).
 * @param doubleKind Token kind for the doubled logical operator.
 * @return Always true.
 */
internal fun KotlinTokenStream.emitLogical(expected: Char, doubleKind: TokenKind): Boolean {
    consumeChar()
    val resolved = if (peekChar() == expected.code) {
        consumeChar()
        doubleKind
    } else {
        TokenKind.OPERATOR
    }
    setToken(resolved, "")
    return true
}

/**
 * Emits `.` or `..` range operator token.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitDot(): Boolean {
    consumeChar()
    val resolved = if (peekChar() == '.'.code) {
        consumeChar()
        TokenKind.OPERATOR
    } else {
        TokenKind.DOT
    }
    setToken(resolved, "")
    return true
}

/**
 * Emits `?.`, `?:`, or standalone `?`.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitQuestion(): Boolean {
    consumeChar()
    val resolved = if (peekChar() == '.'.code) {
        consumeChar()
        TokenKind.SAFE_DOT
    } else if (peekChar() == ':'.code) {
        consumeChar()
        TokenKind.OPERATOR
    } else {
        TokenKind.QUESTION
    }
    setToken(resolved, "")
    return true
}

/**
 * Emits `!=`, `!==`, `!!`, or standalone `!`.
 *
 * @return Always true.
 */
internal fun KotlinTokenStream.emitBang(): Boolean {
    consumeChar()
    var tokenText = ""
    val resolved = if (peekChar() == '='.code) {
        consumeChar()
        tokenText = if (peekChar() == '='.code) {
            consumeChar()
            "!=="
        } else {
            "!="
        }
        TokenKind.OPERATOR
    } else if (peekChar() == '!'.code) {
        consumeChar()
        TokenKind.DOUBLE_BANG
    } else {
        TokenKind.BANG
    }
    setToken(resolved, tokenText)
    return true
}
