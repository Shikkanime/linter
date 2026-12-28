package devtools.linter.complexity

/**
 * Reads an unquoted identifier or keyword, slicing inline when contained in the active chunk.
 */
internal fun KotlinTokenStream.readIdentifierOrKeyword() {
    val fastStart = bufferPos
    while (bufferPos < bufferLimit && KotlinKeywordClassifier.isIdentifierPart(buffer[bufferPos]))
        bufferPos++

    if (bufferPos < bufferLimit || eofReached) {
        emitInlineIdentifier(fastStart, bufferPos - fastStart)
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
internal fun KotlinTokenStream.emitInlineIdentifier(start: Int, length: Int) {
    val matched = KotlinKeywordClassifier.classifyKeywordChars(buffer, start, length)
    kind = matched
    if (matched == TokenKind.IDENTIFIER || KotlinKeywordClassifier.isSoftKeyword(matched)) {
        inlineTextStart = start
        inlineTextLength = length
        materializedText = null
    } else {
        inlineTextStart = -1
        inlineTextLength = 0
        materializedText = ""
    }
}

/**
 * Reads an identifier spanning a buffer refill boundary into [textBuilder].
 *
 * @param fastStart Start index of the prefix already scanned in [buffer].
 */
internal fun KotlinTokenStream.emitSpanningIdentifier(fastStart: Int) {
    textBuilder.setLength(0)
    textBuilder.appendRange(buffer, fastStart, bufferPos)
    while (true) {
        val ch = peekChar()
        if (ch < 0 || !KotlinKeywordClassifier.isIdentifierPart(ch.toChar()))
            break
        val next = consumeChar()
        textBuilder.append(next.toChar())
    }
    val word = textBuilder.toString()
    val matched = KotlinKeywordClassifier.classifyKeyword(word)
    val tokenText = if (matched == TokenKind.IDENTIFIER || KotlinKeywordClassifier.isSoftKeyword(matched))
        word
    else
        ""
    setToken(matched, tokenText)
}

/**
 * Reads a backtick-escaped identifier (such as test method sentence names).
 */
internal fun KotlinTokenStream.readBacktickIdentifier() {
    consumeChar()
    textBuilder.setLength(0)
    while (true) {
        val ch = consumeChar()
        if (ch < 0 || ch == '`'.code)
            break
        if (ch == '\n'.code)
            advanceNewlineMetrics()
        textBuilder.append(ch.toChar())
    }
    isBacktickIdentifier = true
    setToken(TokenKind.IDENTIFIER, textBuilder.toString())
}

/**
 * Consumes a Kotlin character literal token.
 */
internal fun KotlinTokenStream.readCharLiteral() {
    consumeChar()
    while (true) {
        val ch = consumeChar()
        if (ch < 0 || ch == '\''.code || ch == '\n'.code)
            break
        if (ch == '\\'.code)
            consumeChar()
    }
    setToken(TokenKind.LITERAL, "")
}

/**
 * Dispatches a Kotlin multi-dollar string literal or falls back to a single operator token.
 *
 * @return True once the token has been emitted.
 */
internal fun KotlinTokenStream.readDollarOrMultiDollarString(): Boolean {
    var dollars = 0
    while (peekCharAt(dollars) == '$'.code)
        dollars++
    if (peekCharAt(dollars) != '"'.code) {
        consumeChar()
        setToken(TokenKind.OPERATOR, "")
        return true
    }
    repeat(dollars) { consumeChar() }
    readStringLiteral(dollarCount = dollars)
    return true
}

/**
 * Opens a standard or triple-quoted Kotlin string literal with [dollarCount] interpolation prefix.
 *
 * @param dollarCount Interpolation dollar prefix length (`1` for standard strings).
 */
internal fun KotlinTokenStream.readStringLiteral(dollarCount: Int) {
    val isTriple = peekCharAt(1) == '"'.code && peekCharAt(2) == '"'.code
    consumeChar()
    if (isTriple) {
        consumeChar()
        consumeChar()
    }
    scanStringBody(isTriple, dollarCount)
}

/**
 * Scans characters inside a string literal until closing quotes or `${` interpolation start.
 *
 * @param isTriple True when inside a triple-quoted string.
 * @param dollarCount Number of `$` characters required to open interpolation.
 */
internal fun KotlinTokenStream.scanStringBody(isTriple: Boolean, dollarCount: Int) {
    while (true) {
        val ch = peekChar()
        if (ch < 0) {
            finishLiteralToken()
            return
        }
        if (ch == '$'.code) {
            if (tryEnterTemplateExpression(isTriple, dollarCount)) {
                setToken(TokenKind.TEMPLATE_START, $$"${")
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
internal fun KotlinTokenStream.stepStringChar(ch: Int, isTriple: Boolean): Boolean {
    if (isTriple) {
        if (tryCloseTripleString()) {
            finishLiteralToken()
            return true
        }
        consumeNewlineAware()
        return false
    }
    if (ch == '"'.code) {
        consumeChar()
        finishLiteralToken()
        return true
    }
    if (ch == '\\'.code) {
        consumeChar()
        if (peekChar() >= 0)
            consumeNewlineAware()
        return false
    }
    consumeNewlineAware()
    return false
}

/**
 * Emits a completed literal token.
 */
internal fun KotlinTokenStream.finishLiteralToken() {
    setToken(TokenKind.LITERAL, "")
}

/**
 * Checks for `${` (with [dollarCount] `$` signs) and pushes a template frame if matched.
 *
 * @param isTriple True when inside a triple-quoted string.
 * @param dollarCount Dollar prefix count required for interpolation.
 * @return True when an interpolated expression block was entered.
 */
internal fun KotlinTokenStream.tryEnterTemplateExpression(isTriple: Boolean, dollarCount: Int): Boolean {
    var matched = 0
    while (matched < dollarCount && peekCharAt(matched) == '$'.code)
        matched++
    if (matched != dollarCount || peekCharAt(dollarCount) != '{'.code)
        return false

    repeat(dollarCount + 1) { consumeChar() }
    pushTemplateFrame(isTriple, dollarCount)
    return true
}

/**
 * Records a simple `$ident` template reference against [importTracker] when matched.
 *
 * @param dollarCount Dollar prefix count required for interpolation.
 * @return True when a `$ident` interpolation reference was consumed.
 */
internal fun KotlinTokenStream.tryRecordSimpleTemplateIdentifier(dollarCount: Int): Boolean {
    val tracker = importTracker ?: return false
    if (!tracker.hasPendingUnused)
        return false
    var matched = 0
    while (matched < dollarCount && peekCharAt(matched) == '$'.code)
        matched++
    if (matched != dollarCount)
        return false

    val next = peekCharAt(dollarCount)
    if (next < 0 || !KotlinKeywordClassifier.isIdentifierStart(next.toChar()))
        return false

    repeat(dollarCount) { consumeChar() }
    val start = bufferPos
    while (bufferPos < bufferLimit && KotlinKeywordClassifier.isIdentifierPart(buffer[bufferPos]))
        bufferPos++
    if (bufferPos > start)
        tracker.markUsedFromChars(buffer, start, bufferPos - start)
    return true
}

/**
 * Consumes closing `"""` (and any adjacent extra quotes) at the end of a raw string.
 *
 * @return True when a closing triple-quote sequence was consumed.
 */
internal fun KotlinTokenStream.tryCloseTripleString(): Boolean {
    if (peekChar() != '"'.code || peekCharAt(1) != '"'.code || peekCharAt(2) != '"'.code)
        return false
    var quotes = 0
    while (peekChar() == '"'.code) {
        consumeChar()
        quotes++
    }
    return quotes >= 3
}

/**
 * Closes the innermost string template expression when `}` matches depth 0 inside it.
 *
 * @return True when the stream should resume scanning the enclosing string after `}`.
 */
internal fun KotlinTokenStream.tryCloseTemplateExpression(): Boolean {
    if (templateDepth == 0)
        return false

    val top = templateDepth - 1
    if (templateBraceDepth[top] > 0)
        return false

    consumeChar()
    pendingResumeTriple = templateTripleQuoted[top]
    pendingResumeDollars = templateDollarCount[top]
    pendingResumeString = true
    templateDepth--
    return true
}

/**
 * Pushes a string template state frame onto the dynamically resized stack arrays.
 *
 * @param isTriple True when the template belongs to a triple-quoted string.
 * @param dollarCount Number of `$` prefixes for this string literal.
 */
internal fun KotlinTokenStream.pushTemplateFrame(isTriple: Boolean, dollarCount: Int) {
    if (templateDepth == templateBraceDepth.size) {
        val newSize = if (templateBraceDepth.isEmpty())
            8
        else
            templateBraceDepth.size * 2
        templateTripleQuoted = templateTripleQuoted.copyOf(newSize)
        templateDollarCount = templateDollarCount.copyOf(newSize)
        templateBraceDepth = templateBraceDepth.copyOf(newSize)
    }
    templateTripleQuoted[templateDepth] = isTriple
    templateDollarCount[templateDepth] = dollarCount
    templateBraceDepth[templateDepth] = 0
    templateDepth++
}

/**
 * Consumes an integer, hex, binary, or float literal prefix without decimal dot handling.
 */
internal fun KotlinTokenStream.readNumberLiteral() {
    while (true) {
        val ch = peekChar()
        if (ch < 0 || !isNumberLiteralChar(ch.toChar()))
            break
        consumeChar()
    }
    setToken(TokenKind.LITERAL, "")
}

/**
 * Returns whether [c] may continue a numeric literal token.
 *
 * @param c Character to test.
 * @return True for ASCII digits, letters (suffixes/hex), or underscores.
 */
internal fun KotlinTokenStream.isNumberLiteralChar(c: Char): Boolean =
    c in '0'..'9' ||
        c in 'a'..'z' ||
        c in 'A'..'Z' ||
        c == '_'
