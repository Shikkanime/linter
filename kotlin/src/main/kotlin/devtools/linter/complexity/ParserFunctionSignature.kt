package devtools.linter.complexity

import devtools.linter.unused.DeclaredFunction

/**
 * Reads top-level parameter identifiers from a function parameter list into [target].
 *
 * @param target Optional reusable list populated with declared parameter names.
 */
internal fun KotlinComplexityParser.readParameterNames(target: MutableList<String>?) {
    tokens.advance()
    val state = ParamReadState()
    while (tokens.kind != TokenKind.EOF && state.parenDepth > 0)
        stepParameterToken(state, target)
}

/**
 * Processes one token inside a function parameter list, tracking depth and callable refs.
 *
 * @param state Mutable parameter parsing state.
 * @param target Optional output list receiving parameter names.
 */
internal fun KotlinComplexityParser.stepParameterToken(state: ParamReadState, target: MutableList<String>?) {
    val current = tokens.kind
    if (current == TokenKind.LPAREN || current == TokenKind.RPAREN) {
        state.parenDepth += if (current == TokenKind.LPAREN)
            1
        else
            -1
        tokens.advance()
        state.prevKind = current
        return
    }
    val atTopLevel = state.parenDepth == 1 && state.angleDepth == 0 && state.bracketDepth == 0
    if (atTopLevel && stepTopLevelParamToken(current, state, target))
        return

    state.angleDepth = updateBracketDepth(current, TokenKind.LT, TokenKind.GT, state.angleDepth)
    state.bracketDepth = updateBracketDepth(
        current,
        TokenKind.LBRACKET,
        TokenKind.RBRACKET,
        state.bracketDepth
    )
    if (current == TokenKind.IDENTIFIER && functionTracker != null) {
        recordBalancedIdentifierIfCallable(state.prevKind)
        state.prevKind = TokenKind.IDENTIFIER
        return
    }
    tokens.advance()
    state.prevKind = current
}

/**
 * Handles top-level tokens inside a function parameter list (annotations, `:`, `=`, names).
 *
 * @param current Current [TokenKind].
 * @param state Mutable parameter parsing state.
 * @param target Optional output list receiving parameter names.
 * @return True when [current] was handled at top level.
 */
internal fun KotlinComplexityParser.stepTopLevelParamToken(
    current: TokenKind,
    state: ParamReadState,
    target: MutableList<String>?
): Boolean {
    when (current) {
        TokenKind.AT -> {
            skipAnnotation()
            state.prevKind = null
            return true
        }
        TokenKind.COMMA -> {
            state.inDefault = false
            state.expectingName = true
            tokens.advance()
            state.prevKind = current
            return true
        }
        TokenKind.COLON -> {
            state.expectingName = false
            tokens.advance()
            state.prevKind = current
            return true
        }
        TokenKind.EQ -> {
            lastFunctionHasDefaultParam = true
            state.inDefault = true
            state.expectingName = false
            tokens.advance()
            state.prevKind = current
            return true
        }
        TokenKind.IDENTIFIER -> return captureParamNameIfExpected(state, target)
        else -> return false
    }
}

/**
 * Captures a parameter name if expected and not a parameter modifier (`vararg`, etc.).
 *
 * @param state Mutable parameter parsing state.
 * @param target Optional output list receiving parameter names.
 * @return True when a parameter name was consumed.
 */
internal fun KotlinComplexityParser.captureParamNameIfExpected(
    state: ParamReadState,
    target: MutableList<String>?
): Boolean {
    if (!state.expectingName || state.inDefault || isParamModifier())
        return false
    target?.add(tokens.text)
    state.expectingName = false
    tokens.advance()
    state.prevKind = TokenKind.IDENTIFIER
    return true
}

/**
 * Returns whether the current identifier is a Kotlin parameter modifier keyword.
 *
 * @return True for `vararg`, `noinline`, or `crossinline`.
 */
internal fun KotlinComplexityParser.isParamModifier(): Boolean =
    tokens.textEquals("vararg") ||
        tokens.textEquals("noinline") ||
        tokens.textEquals("crossinline")

/**
 * Updates a nested delimiter counter (`<...>` or `[...]`) on [open] or [close].
 *
 * @param current Current [TokenKind].
 * @param open Opening delimiter kind.
 * @param close Closing delimiter kind.
 * @param depth Current nesting depth.
 * @return Updated nesting depth.
 */
internal fun KotlinComplexityParser.updateBracketDepth(
    current: TokenKind,
    open: TokenKind,
    close: TokenKind,
    depth: Int
): Int {
    if (current == open)
        return depth + 1
    if (current == close && depth > 0)
        return depth - 1
    return depth
}

/**
 * Registers a declared function with [functionTracker] for unused-function verification.
 *
 * @param qualifiedName Scope-qualified function name.
 * @param fnName Simple function identifier.
 * @param line One-based line number of the `fun` keyword.
 * @param visibility Visibility modifier (`public`, `internal`, `protected`, or `private`).
 */
internal fun KotlinComplexityParser.registerDeclaredFunction(
    qualifiedName: String,
    fnName: String,
    line: Int,
    visibility: String
) {
    val tracker = functionTracker ?: return
    tracker.addDeclaration(
        DeclaredFunction(
            path = displayPath,
            qualifiedName = qualifiedName,
            simpleName = fnName,
            line = line,
            visibility = visibility,
            isPrivate = visibility == "private"
        )
    )
}

/**
 * Reads the simple function name (and tracks whether it used backticks) up to `(` or body start.
 *
 * @return Simple function identifier, or null for anonymous functions.
 */
internal fun KotlinComplexityParser.readFunctionNameBeforeParams(): String? {
    lastFunctionHasTypeParams = tokens.kind == TokenKind.LT
    if (lastFunctionHasTypeParams)
        skipAngleBrackets()

    lastFunctionNameWasBacktick = false
    var lastName: String? = null
    while (tokens.kind != TokenKind.EOF) {
        when (tokens.kind) {
            TokenKind.LPAREN,
            TokenKind.LBRACE,
            TokenKind.EQ,
            TokenKind.SEMICOLON,
            TokenKind.RBRACE -> return lastName
            TokenKind.LT -> skipAngleBrackets()
            TokenKind.IDENTIFIER -> {
                lastName = tokens.text
                lastFunctionNameWasBacktick = tokens.isBacktickIdentifier
                tokens.advance()
            }
            else -> {
                if (isSoftKeywordToken(tokens.kind)) {
                    lastName = tokens.text
                    lastFunctionNameWasBacktick = false
                }
                tokens.advance()
            }
        }
    }
    return lastName
}

/**
 * Advances past return types, annotations, and `where` clauses to the function body delimiter.
 *
 * @param afterColon True when positioned immediately after `:` expecting a return type.
 * @return [TokenKind.LBRACE], [TokenKind.EQ], or [TokenKind.EOF] when bodyless.
 */
internal fun KotlinComplexityParser.seekFunctionBodyStart(afterColon: Boolean = false): TokenKind {
    var expectingType = afterColon
    while (tokens.kind != TokenKind.EOF) {
        when (tokens.kind) {
            TokenKind.LBRACE -> return TokenKind.LBRACE
            TokenKind.EQ -> return TokenKind.EQ
            TokenKind.SEMICOLON, TokenKind.RBRACE -> return TokenKind.EOF
            TokenKind.ARROW, TokenKind.DOT -> {
                tokens.advance()
                expectingType = true
            }
            TokenKind.LPAREN -> {
                skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                expectingType = false
            }
            TokenKind.LT -> {
                skipAngleBrackets()
                expectingType = false
            }
            TokenKind.AT -> {
                if (tokens.hadNewlineBefore)
                    return TokenKind.EOF
                skipAnnotation()
            }
            else -> {
                if (isSignatureDeclarationStopToken(tokens.kind, expectingType))
                    return TokenKind.EOF
                tokens.advance()
                expectingType = false
            }
        }
    }
    return TokenKind.EOF
}

/**
 * Returns whether [kind] starts a new declaration on a new line, ending a bodyless signature.
 *
 * @param kind Current [TokenKind].
 * @param expectingType True when immediately after `:`, `->`, or `.` inside a return type.
 * @return True when [kind] introduces a following declaration after a newline.
 */
internal fun KotlinComplexityParser.isSignatureDeclarationStopToken(
    kind: TokenKind,
    expectingType: Boolean
): Boolean {
    if (!tokens.hadNewlineBefore)
        return false
    if (kind == TokenKind.IDENTIFIER && isModifierWord(tokens.text))
        return !tokens.textEquals("suspend") || !expectingType
    return when (kind) {
        TokenKind.KW_FUN,
        TokenKind.KW_VAL,
        TokenKind.KW_VAR,
        TokenKind.KW_CLASS,
        TokenKind.KW_INTERFACE,
        TokenKind.KW_OBJECT,
        TokenKind.KW_CONSTRUCTOR,
        TokenKind.KW_INIT,
        TokenKind.KW_ENUM,
        TokenKind.KW_COMPANION,
        TokenKind.KW_TYPEALIAS -> true
        else -> false
    }
}
