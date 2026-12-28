package devtools.linter.complexity

internal enum class TokenKind {
    EOF,
    IDENTIFIER,
    KW_PACKAGE,
    KW_IMPORT,
    KW_AS,
    KW_CLASS,
    KW_INTERFACE,
    KW_OBJECT,
    KW_ENUM,
    KW_COMPANION,
    KW_FUN,
    KW_VAL,
    KW_VAR,
    KW_CONSTRUCTOR,
    KW_INIT,
    KW_IF,
    KW_ELSE,
    KW_WHEN,
    KW_FOR,
    KW_WHILE,
    KW_DO,
    KW_TRY,
    KW_CATCH,
    KW_FINALLY,
    KW_BREAK,
    KW_CONTINUE,
    KW_RETURN,
    KW_THROW,
    KW_THIS,
    KW_WHERE,
    KW_BY,
    KW_TYPEALIAS,
    LBRACE,
    RBRACE,
    LPAREN,
    RPAREN,
    LBRACKET,
    RBRACKET,
    LT,
    GT,
    SEMICOLON,
    COMMA,
    COLON,
    EQ,
    ARROW,
    ANDAND,
    OROR,
    DOT,
    SAFE_DOT,
    DOUBLE_COLON,
    AT,
    BANG,
    DOUBLE_BANG,
    QUESTION,
    TEMPLATE_START,
    LITERAL,
    OPERATOR
}

internal fun interface TokenObserver {
    /**
     * Observes the newly read token in [tokens].
     *
     * @param tokens Token stream positioned on the new current token.
     */
    fun onToken(tokens: KotlinTokenStream)
}

internal object KotlinKeywordClassifier {
    /**
     * Returns whether [tokenKind] represents a soft Kotlin keyword that also acts as an identifier.
     *
     * @param tokenKind Token classification to check.
     * @return True when [tokenKind] can carry identifier text.
     */
    fun isSoftKeyword(tokenKind: TokenKind): Boolean =
        tokenKind == TokenKind.KW_INIT ||
            tokenKind == TokenKind.KW_ENUM ||
            tokenKind == TokenKind.KW_COMPANION ||
            tokenKind == TokenKind.KW_CONSTRUCTOR ||
            tokenKind == TokenKind.KW_WHERE ||
            tokenKind == TokenKind.KW_BY

    /**
     * Returns whether [ch] can begin a Kotlin identifier.
     *
     * @param ch Character to test.
     * @return True for letters or underscore.
     */
    fun isIdentifierStart(ch: Char): Boolean =
        ch in 'a'..'z' ||
            ch in 'A'..'Z' ||
            ch == '_' ||
            (ch.code >= 128 && Character.isLetter(ch))

    /**
     * Returns whether [ch] can continue a Kotlin identifier.
     *
     * @param ch Character to test.
     * @return True for letters, digits, or underscore.
     */
    fun isIdentifierPart(ch: Char): Boolean =
        ch in 'a'..'z' ||
            ch in 'A'..'Z' ||
            ch in '0'..'9' ||
            ch == '_' ||
            (ch.code >= 128 && Character.isLetterOrDigit(ch))

    /**
     * Classifies `buf[start until start + len]` as a Kotlin keyword or [TokenKind.IDENTIFIER].
     *
     * @param buf Source character buffer.
     * @param start Inclusive start index in [buf].
     * @param len Identifier character length.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyKeywordChars(buf: CharArray, start: Int, len: Int): TokenKind =
        when (len) {
            2 -> classifyLen2(buf, start)
            3 -> classifyLen3(buf, start)
            4 -> classifyLen4(buf, start)
            5 -> classifyLen5(buf, start)
            6 -> classifyLen6(buf, start)
            7 -> classifyLen7(buf, start)
            8 -> classifyLen8(buf, start)
            9 -> classifyLen9(buf, start)
            11 -> if (matches(buf, start, "constructor"))
                TokenKind.KW_CONSTRUCTOR
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Classifies a 2-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen2(buf: CharArray, s: Int): TokenKind {
        val c0 = buf[s]
        val c1 = buf[s + 1]
        if (c0 == 'i' && c1 == 'f')
            return TokenKind.KW_IF
        if (c0 == 'd' && c1 == 'o')
            return TokenKind.KW_DO
        if (c0 == 'b' && c1 == 'y')
            return TokenKind.KW_BY
        if (c0 == 'a' && c1 == 's')
            return TokenKind.KW_AS
        return TokenKind.IDENTIFIER
    }

    /**
     * Classifies a 3-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen3(buf: CharArray, s: Int): TokenKind =
        when (buf[s]) {
            'f' -> when {
                buf[s + 1] == 'u' && buf[s + 2] == 'n' -> TokenKind.KW_FUN
                buf[s + 1] == 'o' && buf[s + 2] == 'r' -> TokenKind.KW_FOR
                else -> TokenKind.IDENTIFIER
            }
            'v' -> when {
                buf[s + 1] == 'a' && buf[s + 2] == 'l' -> TokenKind.KW_VAL
                buf[s + 1] == 'a' && buf[s + 2] == 'r' -> TokenKind.KW_VAR
                else -> TokenKind.IDENTIFIER
            }
            't' -> if (buf[s + 1] == 'r' && buf[s + 2] == 'y')
                TokenKind.KW_TRY
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Classifies a 4-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen4(buf: CharArray, s: Int): TokenKind =
        when (buf[s]) {
            'e' -> when {
                matches(buf, s, "else") -> TokenKind.KW_ELSE
                matches(buf, s, "enum") -> TokenKind.KW_ENUM
                else -> TokenKind.IDENTIFIER
            }
            'w' -> if (matches(buf, s, "when"))
                TokenKind.KW_WHEN
            else
                TokenKind.IDENTIFIER
            't' -> if (matches(buf, s, "this"))
                TokenKind.KW_THIS
            else
                TokenKind.IDENTIFIER
            'i' -> if (matches(buf, s, "init"))
                TokenKind.KW_INIT
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Classifies a 5-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen5(buf: CharArray, s: Int): TokenKind =
        when (buf[s]) {
            'c' -> when {
                matches(buf, s, "class") -> TokenKind.KW_CLASS
                matches(buf, s, "catch") -> TokenKind.KW_CATCH
                else -> TokenKind.IDENTIFIER
            }
            'w' -> when {
                matches(buf, s, "while") -> TokenKind.KW_WHILE
                matches(buf, s, "where") -> TokenKind.KW_WHERE
                else -> TokenKind.IDENTIFIER
            }
            'b' -> if (matches(buf, s, "break"))
                TokenKind.KW_BREAK
            else
                TokenKind.IDENTIFIER
            't' -> if (matches(buf, s, "throw"))
                TokenKind.KW_THROW
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Classifies a 6-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen6(buf: CharArray, s: Int): TokenKind =
        when (buf[s]) {
            'r' -> if (matches(buf, s, "return"))
                TokenKind.KW_RETURN
            else
                TokenKind.IDENTIFIER
            'o' -> if (matches(buf, s, "object"))
                TokenKind.KW_OBJECT
            else
                TokenKind.IDENTIFIER
            'i' -> if (matches(buf, s, "import"))
                TokenKind.KW_IMPORT
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Classifies a 7-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen7(buf: CharArray, s: Int): TokenKind =
        when (buf[s]) {
            'f' -> if (matches(buf, s, "finally"))
                TokenKind.KW_FINALLY
            else
                TokenKind.IDENTIFIER
            'p' -> if (matches(buf, s, "package"))
                TokenKind.KW_PACKAGE
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Classifies an 8-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen8(buf: CharArray, s: Int): TokenKind =
        if (matches(buf, s, "continue"))
            TokenKind.KW_CONTINUE
        else
            TokenKind.IDENTIFIER

    /**
     * Classifies a 9-character identifier in [buf] starting at [s].
     *
     * @param buf Source character buffer.
     * @param s Inclusive start index.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyLen9(buf: CharArray, s: Int): TokenKind =
        when (buf[s]) {
            'i' -> if (matches(buf, s, "interface"))
                TokenKind.KW_INTERFACE
            else
                TokenKind.IDENTIFIER
            'c' -> if (matches(buf, s, "companion"))
                TokenKind.KW_COMPANION
            else
                TokenKind.IDENTIFIER
            't' -> if (matches(buf, s, "typealias"))
                TokenKind.KW_TYPEALIAS
            else
                TokenKind.IDENTIFIER
            else -> TokenKind.IDENTIFIER
        }

    /**
     * Checks whether `buf[start..]` matches [expected] character by character.
     *
     * @param buf Source character buffer.
     * @param start Inclusive start index in [buf].
     * @param expected Expected keyword string.
     * @return True when [expected] matches at [start].
     */
    fun matches(buf: CharArray, start: Int, expected: String): Boolean {
        for (i in expected.indices) {
            if (buf[start + i] != expected[i])
                return false
        }
        return true
    }

    /**
     * Classifies a materialized [word] spanning a chunk boundary as a keyword or identifier.
     *
     * @param word Materialized identifier text.
     * @return Matched keyword [TokenKind], or [TokenKind.IDENTIFIER].
     */
    fun classifyKeyword(word: String): TokenKind =
        when (word) {
            "package" -> TokenKind.KW_PACKAGE
            "import" -> TokenKind.KW_IMPORT
            "as" -> TokenKind.KW_AS
            "class" -> TokenKind.KW_CLASS
            "interface" -> TokenKind.KW_INTERFACE
            "object" -> TokenKind.KW_OBJECT
            "enum" -> TokenKind.KW_ENUM
            "companion" -> TokenKind.KW_COMPANION
            "fun" -> TokenKind.KW_FUN
            "val" -> TokenKind.KW_VAL
            "var" -> TokenKind.KW_VAR
            "constructor" -> TokenKind.KW_CONSTRUCTOR
            "init" -> TokenKind.KW_INIT
            "if" -> TokenKind.KW_IF
            "else" -> TokenKind.KW_ELSE
            "when" -> TokenKind.KW_WHEN
            "for" -> TokenKind.KW_FOR
            "while" -> TokenKind.KW_WHILE
            "do" -> TokenKind.KW_DO
            "try" -> TokenKind.KW_TRY
            "catch" -> TokenKind.KW_CATCH
            "finally" -> TokenKind.KW_FINALLY
            "break" -> TokenKind.KW_BREAK
            "continue" -> TokenKind.KW_CONTINUE
            "return" -> TokenKind.KW_RETURN
            "throw" -> TokenKind.KW_THROW
            "this" -> TokenKind.KW_THIS
            "where" -> TokenKind.KW_WHERE
            "by" -> TokenKind.KW_BY
            "typealias" -> TokenKind.KW_TYPEALIAS
            else -> TokenKind.IDENTIFIER
        }
}
