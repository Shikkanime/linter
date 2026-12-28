package devtools.linter.complexity
import devtools.linter.unused.DeclaredFunction

internal class ParserFunctionSignature(private val parser: KotlinComplexityParser) {
    private data class ReceiverScanState(
        var lastName: String? = null,
        var nullable: Boolean = false,
        var specialized: Boolean = false,
        var nonTypeReceiver: Boolean = false
    )

    private data class TypeArgScanState(
        var depth: Int = 0,
        var argHasIdent: Boolean = false,
        var argMatchesParam: Boolean = false,
        var specialized: Boolean = false
    )

    /**
     * Reads top-level parameter identifiers from a function parameter list into [target].
     *
     * @param target Optional reusable list populated with declared parameter names.
     */
    fun readParameterNames(target: MutableList<String>?) {
        parser.tokens.advance()
        val state = ParamReadState()
        while (parser.tokens.kind != TokenKind.EOF && state.parenDepth > 0)
            stepParameterToken(state, target)
    }

    /**
     * Processes one token inside a function parameter list, tracking depth and callable refs.
     *
     * @param state Mutable parameter parsing state.
     * @param target Optional output list receiving parameter names.
     */
    private fun stepParameterToken(state: ParamReadState, target: MutableList<String>?) {
        val current = parser.tokens.kind
        if (current == TokenKind.LPAREN || current == TokenKind.RPAREN) {
            state.parenDepth += if (current == TokenKind.LPAREN)
                1
            else
                -1
            parser.tokens.advance()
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
        if (current == TokenKind.IDENTIFIER && parser.functionTracker != null) {
            parser.headerAndAnnotations.recordBalancedIdentifierIfCallable(state.prevKind)
            state.prevKind = TokenKind.IDENTIFIER
            return
        }
        parser.tokens.advance()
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
    private fun stepTopLevelParamToken(
        current: TokenKind,
        state: ParamReadState,
        target: MutableList<String>?
    ): Boolean {
        when (current) {
            TokenKind.AT -> {
                parser.headerAndAnnotations.skipAnnotation()
                state.prevKind = null
                return true
            }
            TokenKind.COMMA -> {
                state.inDefault = false
                state.expectingName = true
                parser.tokens.advance()
                state.prevKind = current
                return true
            }
            TokenKind.COLON -> {
                state.expectingName = false
                parser.tokens.advance()
                state.prevKind = current
                return true
            }
            TokenKind.EQ -> {
                parser.lastFunctionHasDefaultParam = true
                state.inDefault = true
                state.expectingName = false
                parser.tokens.advance()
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
    private fun captureParamNameIfExpected(
        state: ParamReadState,
        target: MutableList<String>?
    ): Boolean {
        if (!state.expectingName || state.inDefault || isParamModifier())
            return false
        target?.add(parser.tokens.text)
        state.expectingName = false
        parser.tokens.advance()
        state.prevKind = TokenKind.IDENTIFIER
        return true
    }

    /**
     * Returns whether the current identifier is a Kotlin parameter modifier keyword.
     *
     * @return True for `vararg`, `noinline`, or `crossinline`.
     */
    private fun isParamModifier(): Boolean =
        parser.tokens.textEquals("vararg") ||
            parser.tokens.textEquals("noinline") ||
            parser.tokens.textEquals("crossinline")

    /**
     * Updates a nested delimiter counter (`<...>` or `[...]`) on [open] or [close].
     *
     * @param current Current [TokenKind].
     * @param open Opening delimiter kind.
     * @param close Closing delimiter kind.
     * @param depth Current nesting depth.
     * @return Updated nesting depth.
     */
    private fun updateBracketDepth(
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
    fun registerDeclaredFunction(
        qualifiedName: String,
        fnName: String,
        line: Int,
        visibility: String
    ) {
        val tracker = parser.functionTracker ?: return
        tracker.addDeclaration(
            DeclaredFunction(
                path = parser.displayPath,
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
    fun readFunctionNameBeforeParams(): String? {
        parser.lastExtensionReceiverSimple = null
        parser.lastExtensionReceiverQualified = null
        val trackExt = parser.styleOptions.enabled && parser.styleOptions.sameModuleExtension
        val typeParams = parser.fnTypeParamScratch
        typeParams.clear()
        val segments = parser.receiverSegmentsScratch
        segments.clear()

        parser.lastFunctionHasTypeParams = parser.tokens.kind == TokenKind.LT
        val hasBounded = readOptionalFunctionTypeParams(trackExt, typeParams)
        parser.lastFunctionNameWasBacktick = false
        val scan = ReceiverScanState(specialized = hasBounded)
        while (parser.tokens.kind != TokenKind.EOF) {
            if (!stepFunctionHeaderToken(scan, trackExt, typeParams, segments))
                break
        }
        if (trackExt && !scan.nonTypeReceiver)
            captureFunctionExtensionReceiver(segments, scan.nullable, scan.specialized)
        return scan.lastName
    }

    /**
     * Reads optional leading `<...>` type parameters on a function declaration.
     *
     * @param trackExt True when capturing type parameter names for extension analysis.
     * @param typeParams Reusable list receiving unconstrained type parameter names.
     * @return True when any type parameter declares a `:` upper bound.
     */
    private fun readOptionalFunctionTypeParams(
        trackExt: Boolean,
        typeParams: ArrayList<String>
    ): Boolean {
        if (!parser.lastFunctionHasTypeParams)
            return false
        if (trackExt)
            return readTypeParamsForExtension(typeParams)
        parser.headerAndAnnotations.skipAngleBrackets()
        return false
    }

    /**
     * Advances through one token of a function header before `(`, `{`, or `=`.
     *
     * @param scan Mutable receiver/name scanning state.
     * @param trackExt True when capturing receiver segments and flags.
     * @param typeParams Unconstrained type parameter names declared on the function.
     * @param segments Reusable list collecting identifier segments before `(`.
     * @return True to continue scanning, false when the function name section ends.
     */
    private fun stepFunctionHeaderToken(
        scan: ReceiverScanState,
        trackExt: Boolean,
        typeParams: List<String>,
        segments: ArrayList<String>
    ): Boolean {
        when (parser.tokens.kind) {
            TokenKind.LPAREN -> return handleHeaderLParen(scan)
            TokenKind.LBRACE, TokenKind.EQ, TokenKind.SEMICOLON, TokenKind.RBRACE -> return false
            TokenKind.LT -> handleHeaderTypeArgs(scan, trackExt, typeParams)
            TokenKind.QUESTION, TokenKind.SAFE_DOT -> handleNullableReceiverToken(scan, trackExt)
            TokenKind.IDENTIFIER -> handleHeaderIdentifier(scan, trackExt, segments)
            else -> handleHeaderOtherToken(scan, trackExt, segments)
        }
        return true
    }

    /**
     * Handles `(` in a function header: skips functional receivers or terminates at parameter list.
     *
     * @param scan Mutable receiver/name scanning state.
     * @return True to continue scanning after a functional receiver, false at parameters.
     */
    private fun handleHeaderLParen(scan: ReceiverScanState): Boolean {
        if (scan.lastName != null)
            return false
        scan.nonTypeReceiver = true
        parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        return true
    }

    /**
     * Handles `<...>` type arguments on a function receiver.
     *
     * @param scan Mutable receiver/name scanning state.
     * @param trackExt True when checking whether type arguments specialize the receiver.
     * @param typeParams Unconstrained type parameter names declared on the function.
     */
    private fun handleHeaderTypeArgs(
        scan: ReceiverScanState,
        trackExt: Boolean,
        typeParams: List<String>
    ) {
        if (!trackExt) {
            parser.headerAndAnnotations.skipAngleBrackets()
            return
        }
        if (isSpecializedTypeArgs(typeParams))
            scan.specialized = true
    }

    /**
     * Marks a receiver nullable on `?` or `?.` and consumes the token.
     *
     * @param scan Mutable receiver/name scanning state.
     * @param trackExt True when tracking receiver nullability.
     */
    private fun handleNullableReceiverToken(scan: ReceiverScanState, trackExt: Boolean) {
        if (trackExt)
            scan.nullable = true
        parser.tokens.advance()
    }

    /**
     * Records an identifier token inside a function receiver/name sequence.
     *
     * @param scan Mutable receiver/name scanning state.
     * @param trackExt True when collecting receiver segments.
     * @param segments Reusable list collecting identifier segments.
     */
    private fun handleHeaderIdentifier(
        scan: ReceiverScanState,
        trackExt: Boolean,
        segments: ArrayList<String>
    ) {
        val text = parser.tokens.text
        scan.lastName = text
        parser.lastFunctionNameWasBacktick = parser.tokens.isBacktickIdentifier
        if (trackExt)
            segments.add(text)
        parser.tokens.advance()
    }

    /**
     * Records soft keywords or skips punctuation inside a function receiver/name sequence.
     *
     * @param scan Mutable receiver/name scanning state.
     * @param trackExt True when collecting receiver segments.
     * @param segments Reusable list collecting identifier segments.
     */
    private fun handleHeaderOtherToken(
        scan: ReceiverScanState,
        trackExt: Boolean,
        segments: ArrayList<String>
    ) {
        if (parser.headerAndAnnotations.isSoftKeywordToken(parser.tokens.kind)) {
            val text = parser.tokens.text
            scan.lastName = text
            parser.lastFunctionNameWasBacktick = false
            if (trackExt)
                segments.add(text)
        }
        parser.tokens.advance()
    }

    /**
     * Parses `<...>` function type parameter names into [target] and detects any `:` upper bound.
     *
     * @param target Reusable list populated with declared type parameter identifiers.
     * @return True when any type parameter declares a `:` bound constraint.
     */
    internal fun readTypeParamsForExtension(target: ArrayList<String>): Boolean {
        if (parser.tokens.kind != TokenKind.LT)
            return false
        var depth = 0
        var expectingName = true
        var hasBound = false
        while (parser.tokens.kind != TokenKind.EOF) {
            val k = parser.tokens.kind
            if (k == TokenKind.LT) {
                depth++
            } else if (k == TokenKind.GT) {
                depth--
                parser.tokens.advance()
                if (depth == 0)
                    return hasBound
                continue
            } else if (depth == 1) {
                val result = stepTopLevelTypeParam(k, expectingName, target)
                hasBound = hasBound || result.first
                expectingName = result.second
            }
            parser.tokens.advance()
        }
        return hasBound
    }

    /**
     * Handles a single token at top level of a `<...>` type parameter list.
     *
     * @param kind Current token kind.
     * @param expectingName True when the next identifier names a type parameter.
     * @param target Output list receiving declared type parameter names.
     * @return Pair `(sawBound, nextExpectingName)`.
     */
    private fun stepTopLevelTypeParam(
        kind: TokenKind,
        expectingName: Boolean,
        target: ArrayList<String>
    ): Pair<Boolean, Boolean> {
        if (kind == TokenKind.COLON)
            return true to expectingName
        if (kind == TokenKind.COMMA)
            return false to true
        if (kind == TokenKind.IDENTIFIER && expectingName && !isVarianceModifier()) {
            target.add(parser.tokens.text)
            return false to false
        }
        return false to expectingName
    }

    /**
     * Returns whether the current identifier is a Kotlin variance modifier (`in` or `out`).
     *
     * @return True for `in` or `out`.
     */
    private fun isVarianceModifier(): Boolean =
        parser.tokens.textEquals("in") || parser.tokens.textEquals("out")

    /**
     * Skips `<...>` type arguments on an extension receiver and checks if they specialize it.
     *
     * @param unconstrainedTypeParams Unconstrained type parameter names declared on the callable.
     * @return True when any argument is specialized (not a bare matching type parameter).
     */
    internal fun isSpecializedTypeArgs(unconstrainedTypeParams: List<String>): Boolean {
        if (parser.tokens.kind != TokenKind.LT)
            return false
        val state = TypeArgScanState()
        while (parser.tokens.kind != TokenKind.EOF) {
            val done = stepTypeArgToken(state, unconstrainedTypeParams)
            if (done)
                return state.specialized
        }
        return true
    }

    /**
     * Advances through one token inside a receiver `<...>` type argument list.
     *
     * @param state Mutable type-argument scanning state.
     * @param unconstrainedTypeParams Unconstrained type parameter names declared on the callable.
     * @return True when the outer `>` closed the type argument list.
     */
    private fun stepTypeArgToken(
        state: TypeArgScanState,
        unconstrainedTypeParams: List<String>
    ): Boolean {
        val k = parser.tokens.kind
        if (k == TokenKind.LT) {
            state.depth++
            if (state.depth > 1)
                state.specialized = true
        } else if (k == TokenKind.GT) {
            checkClosingTypeArg(state)
            state.depth--
            parser.tokens.advance()
            return state.depth == 0
        } else if (state.depth == 1) {
            stepTopLevelTypeArg(k, state, unconstrainedTypeParams)
        }
        parser.tokens.advance()
        return false
    }

    /**
     * Checks whether the current top-level type argument matches an unconstrained type parameter.
     *
     * @param state Mutable type-argument scanning state.
     */
    private fun checkClosingTypeArg(state: TypeArgScanState) {
        if (state.depth != 1)
            return
        if (!state.argHasIdent || !state.argMatchesParam)
            state.specialized = true
    }

    /**
     * Evaluates one top-level token inside a receiver `<...>` type argument list.
     *
     * @param kind Current token kind.
     * @param state Mutable type-argument scanning state.
     * @param unconstrainedTypeParams Unconstrained type parameter names declared on the callable.
     */
    private fun stepTopLevelTypeArg(
        kind: TokenKind,
        state: TypeArgScanState,
        unconstrainedTypeParams: List<String>
    ) {
        if (kind == TokenKind.COMMA) {
            if (!state.argHasIdent || !state.argMatchesParam)
                state.specialized = true
            state.argHasIdent = false
            state.argMatchesParam = false
            return
        }
        if (kind == TokenKind.IDENTIFIER && !state.argHasIdent) {
            state.argHasIdent = true
            state.argMatchesParam = parser.tokens.text in unconstrainedTypeParams
            return
        }
        state.specialized = true
    }

    /**
     * Stores captured extension receiver segments when the receiver is non-nullable and unspecialized.
     *
     * @param segments Collected identifier segments ending with the member name.
     * @param receiverNullable True when the receiver had a `?` nullability suffix.
     * @param receiverSpecialized True when the receiver used specialized or bounded generics.
     */
    private fun captureFunctionExtensionReceiver(
        segments: List<String>,
        receiverNullable: Boolean,
        receiverSpecialized: Boolean
    ) {
        if (segments.size < 2 || receiverNullable || receiverSpecialized)
            return
        val receiverCount = segments.size - 1
        parser.lastExtensionReceiverSimple = segments[receiverCount - 1]
        parser.lastExtensionReceiverQualified = segments.subList(0, receiverCount)
            .joinToString(".")
    }

    /**
     * Advances past return types, annotations, and `where` clauses to the function body delimiter.
     *
     * @param afterColon True when positioned immediately after `:` expecting a return type.
     * @return [TokenKind.LBRACE], [TokenKind.EQ], or [TokenKind.EOF] when bodyless.
     */
    fun seekFunctionBodyStart(afterColon: Boolean = false): TokenKind {
        var expectingType = afterColon
        while (parser.tokens.kind != TokenKind.EOF) {
            when (parser.tokens.kind) {
                TokenKind.LBRACE -> return TokenKind.LBRACE
                TokenKind.EQ -> return TokenKind.EQ
                TokenKind.SEMICOLON, TokenKind.RBRACE -> return TokenKind.EOF
                TokenKind.ARROW, TokenKind.DOT -> {
                    parser.tokens.advance()
                    expectingType = true
                }
                TokenKind.LPAREN -> {
                    parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                    expectingType = false
                }
                TokenKind.LT -> {
                    parser.headerAndAnnotations.skipAngleBrackets()
                    expectingType = false
                }
                TokenKind.AT -> {
                    if (parser.tokens.hadNewlineBefore)
                        return TokenKind.EOF
                    parser.headerAndAnnotations.skipAnnotation()
                }
                else -> {
                    if (isSignatureDeclarationStopToken(parser.tokens.kind, expectingType))
                        return TokenKind.EOF
                    parser.tokens.advance()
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
    private fun isSignatureDeclarationStopToken(
        kind: TokenKind,
        expectingType: Boolean
    ): Boolean {
        if (!parser.tokens.hadNewlineBefore)
            return false
        if (kind == TokenKind.IDENTIFIER && parser.headerAndAnnotations.isModifierWord(parser.tokens.text))
            return !parser.tokens.textEquals("suspend") || !expectingType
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
}
