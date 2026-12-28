package devtools.linter.complexity

internal class BodyIdentifierScorer(private val scorer: BodyComplexityScorer) {
    /**
     * Scores an identifier, call, recursion, or labeled loop inside an operand.
     *
     * @param nesting Current enclosing nesting depth.
     * @param state Mutable operand scanning state.
     * @return True if the identifier introduced a labeled loop construct.
     */
    fun stepIdentifierOperand(
        nesting: Int,
        state: BodyComplexityScorer.OperandState
    ): Boolean {
        val identHadNewline = scorer.tokens.hadNewlineBefore
        val identLine = scorer.tokens.line
        val prevKind = state.prevKind
        val isQualified = prevKind == TokenKind.DOT || prevKind == TokenKind.SAFE_DOT
        val isFilterCall = isQualified && !scorer.tokens.isBacktickIdentifier && scorer.tokens.textEquals("filter")
        val isZeroArg = scorer.operands.isMethodReferenceActive() &&
            scorer.methodRefTracker?.isZeroArgCallee(scorer.tokens) == true
        val handled = scoreIdentifierOrCall(nesting, prevKind, state.prevWasThis)
        updateChainAfterIdentifier(
            state = state,
            handled = handled,
            prevKind = prevKind,
            identHadNewline = identHadNewline,
            identLine = identLine,
            isFilterCall = isFilterCall,
            isZeroArg = isZeroArg
        )
        state.prevKind = handled
        state.prevWasThis = false
        state.consumedAny = true
        return handled == TokenKind.KW_FOR || handled == TokenKind.KW_WHILE || handled == TokenKind.KW_DO
    }

    /**
     * Updates call-chain, filter-chain, and zero-arg-callee state after consuming an identifier operand.
     *
     * @param state Mutable operand scanning state.
     * @param handled Normalized token kind returned by [scoreIdentifierOrCall].
     * @param prevKind Token kind before the identifier.
     * @param identHadNewline True when a newline preceded the identifier itself.
     * @param identLine One-based line number of the identifier.
     * @param isFilterCall True when the qualified identifier is `filter`.
     * @param isZeroArg True when the identifier matched a zero-parameter lambda callee.
     */
    private fun updateChainAfterIdentifier(
        state: BodyComplexityScorer.OperandState,
        handled: TokenKind,
        prevKind: TokenKind?,
        identHadNewline: Boolean,
        identLine: Int,
        isFilterCall: Boolean,
        isZeroArg: Boolean
    ) {
        if (handled != TokenKind.IDENTIFIER || state.typeArgDepth > 0)
            return
        val isDirectCall = isDirectCallFollower()
        val isGenericCandidate = scorer.tokens.kind == TokenKind.LT && !scorer.tokens.hadSpaceBefore
        state.lastCalleeWasZeroArg = isZeroArg && (isDirectCall || isGenericCandidate)
        if (prevKind == TokenKind.DOT || prevKind == TokenKind.SAFE_DOT)
            updateQualifiedChainIdentifier(
                state = state,
                identHadNewline = identHadNewline,
                identLine = identLine,
                isFilterCall = isFilterCall,
                isDirectCall = isDirectCall,
                isGenericCandidate = isGenericCandidate
            )
        else
            startNewChainFromIdentifier(state, isDirectCall, isGenericCandidate)
    }

    /**
     * Updates chain state and emits `chained-call-newline` or `consecutive-filter` on a qualified call.
     *
     * @param state Mutable operand scanning state.
     * @param identHadNewline True when a newline preceded the member identifier.
     * @param identLine One-based line number of the member identifier.
     * @param isFilterCall True when the member identifier is `filter`.
     * @param isDirectCall True when followed by `(` or same-line `{`.
     * @param isGenericCandidate True when followed immediately by `<`.
     */
    private fun updateQualifiedChainIdentifier(
        state: BodyComplexityScorer.OperandState,
        identHadNewline: Boolean,
        identLine: Int,
        isFilterCall: Boolean,
        isDirectCall: Boolean,
        isGenericCandidate: Boolean
    ) {
        val brokeBeforeCall = state.pendingDotNewline || identHadNewline
        if (isDirectCall) {
            if (state.chainHasCall && !brokeBeforeCall)
                scorer.operands.reportChainedCall(state.pendingDotLine)
            else if (!state.chainHasCall && state.chainHasBareReceiver && brokeBeforeCall)
                scorer.operands.reportLeadingChainedCallNewline(state.pendingDotLine)
            if (isFilterCall && state.lastCallWasFilter)
                scorer.operands.reportConsecutiveFilter(identLine)
            state.chainHasCall = true
            state.chainHasBareReceiver = false
            state.lastCallWasFilter = isFilterCall
            state.pendingTrailingFilter =
                isFilterCall && scorer.tokens.kind == TokenKind.LBRACE && !scorer.tokens.hadNewlineBefore
            state.pendingGenericCall = false
        } else if (isGenericCandidate) {
            state.pendingGenericCall = true
            state.pendingGenericCallBrokeLine = brokeBeforeCall
            state.pendingGenericCallDotLine = state.pendingDotLine
            state.pendingGenericIsFilter = isFilterCall
            state.pendingGenericCallLine = identLine
        } else {
            state.chainHasBareReceiver = false
            state.pendingGenericCall = false
            state.lastCallWasFilter = false
            state.pendingTrailingFilter = false
        }
    }

    /**
     * Initializes call-chain tracking on a leading unqualified identifier or constructor call.
     *
     * @param state Mutable operand scanning state.
     * @param isDirectCall True when followed by `(` or same-line `{`.
     * @param isGenericCandidate True when followed immediately by `<`.
     */
    private fun startNewChainFromIdentifier(
        state: BodyComplexityScorer.OperandState,
        isDirectCall: Boolean,
        isGenericCandidate: Boolean
    ) {
        state.chainHasCall = isDirectCall
        state.chainHasBareReceiver = !isDirectCall && !isGenericCandidate
        state.pendingDotLine = -1
        state.pendingDotNewline = false
        state.pendingGenericCall = isGenericCandidate
        state.pendingGenericCallBrokeLine = true
        state.pendingGenericCallDotLine = -1
        state.pendingGenericIsFilter = false
        state.pendingGenericCallLine = -1
        state.lastCallWasFilter = false
        state.pendingTrailingFilter = false
    }

    /**
     * Maps an opening delimiter kind to its closing delimiter kind for lookbehind state tracking.
     *
     * @param kind Opening or simple token kind.
     * @return Normalized trailing [TokenKind].
     */
    fun resolvedPrevKind(kind: TokenKind): TokenKind =
        when (kind) {
            TokenKind.LPAREN -> TokenKind.RPAREN
            TokenKind.LBRACE -> TokenKind.RBRACE
            TokenKind.LBRACKET -> TokenKind.RBRACKET
            else -> kind
        }

    /**
     * Determines whether the current token terminates the active expression operand.
     *
     * @param kind Current [TokenKind].
     * @param consumedAny True if at least one token has been consumed in this operand.
     * @param prevKind Immediately preceding [TokenKind].
     * @param allowComma Whether commas belong to the enclosing construct.
     * @param stopAtAccessor Whether to stop at a newline-starting `get`/`set` accessor.
     * @param inTypeArgs True when scanning inside generic `<...>` call type arguments.
     * @return True when the operand should stop before [kind].
     */
    fun shouldStopExpression(
        kind: TokenKind,
        consumedAny: Boolean,
        prevKind: TokenKind?,
        allowComma: Boolean,
        stopAtAccessor: Boolean,
        inTypeArgs: Boolean = false
    ): Boolean {
        if (isHardExpressionTerminator(kind, allowComma || inTypeArgs, inTypeArgs))
            return true
        if (!consumedAny || inTypeArgs)
            return false
        if (stopAtAccessor && isPropertyAccessorStart(kind, prevKind))
            return true
        return scorer.tokens.hadNewlineBefore && !continuesAcrossNewline(kind, prevKind)
    }

    /**
     * Returns whether the current token starts a property `get` or `set` accessor (with modifiers).
     *
     * @param kind Current [TokenKind].
     * @param prevKind Immediately preceding [TokenKind].
     * @return True when the property initializer has ended before a trailing accessor declaration.
     */
    private fun isPropertyAccessorStart(kind: TokenKind, prevKind: TokenKind?): Boolean {
        if (kind == TokenKind.AT && isValueToken(prevKind))
            return true
        val isIdent = kind == TokenKind.IDENTIFIER && !scorer.tokens.isBacktickIdentifier
        if (!isIdent || !isUnqualifiedMemberContinuation(prevKind))
            return false
        if (scorer.tokens.hadNewlineBefore && isAccessorKeyword())
            return true
        return isAccessorModifierKeyword() || (isAccessorKeyword() && prevKind != TokenKind.OPERATOR)
    }

    /**
     * Returns whether [prevKind] does not qualify or introduce the next identifier as an expression.
     *
     * @param prevKind Immediately preceding [TokenKind].
     * @return True when a member-level accessor keyword/modifier may follow [prevKind].
     */
    private fun isUnqualifiedMemberContinuation(prevKind: TokenKind?): Boolean =
        prevKind != TokenKind.DOT &&
            prevKind != TokenKind.SAFE_DOT &&
            prevKind != TokenKind.DOUBLE_COLON &&
            prevKind != TokenKind.EQ

    /**
     * Returns whether the current identifier is a visibility modifier allowed before `get` / `set`.
     *
     * @return True for `private`, `protected`, `internal`, or `public`.
     */
    private fun isAccessorModifierKeyword(): Boolean =
        scorer.tokens.textEquals("private") ||
            scorer.tokens.textEquals("protected") ||
            scorer.tokens.textEquals("internal") ||
            scorer.tokens.textEquals("public")

    /**
     * Returns whether [kind] unconditionally ends the current logical operand.
     *
     * @param kind Current [TokenKind].
     * @param allowComma Whether commas are consumed as part of the enclosing syntax.
     * @param inTypeArgs True when scanning inside generic `<...>` call type arguments.
     * @return True when [kind] terminates the operand.
     */
    private fun isHardExpressionTerminator(
        kind: TokenKind,
        allowComma: Boolean,
        inTypeArgs: Boolean = false
    ): Boolean =
        when (kind) {
            TokenKind.ANDAND,
            TokenKind.OROR,
            TokenKind.RPAREN,
            TokenKind.RBRACE,
            TokenKind.RBRACKET,
            TokenKind.SEMICOLON,
            TokenKind.KW_ELSE -> true
            TokenKind.ARROW -> !inTypeArgs
            TokenKind.COMMA -> !allowComma
            else -> false
        }

    /**
     * Returns whether the current token is a `get` or `set` property accessor keyword.
     *
     * @return True when the current identifier is `get` or `set`.
     */
    private fun isAccessorKeyword(): Boolean =
        scorer.tokens.kind == TokenKind.IDENTIFIER &&
            (scorer.tokens.textEquals("get") || scorer.tokens.textEquals("set"))

    /**
     * Returns whether [kind] and [prevKind] allow an expression to continue across a newline.
     *
     * @param kind Current [TokenKind].
     * @param prevKind Preceding [TokenKind].
     * @return True when line continuation is valid between [prevKind] and [kind].
     */
    private fun continuesAcrossNewline(kind: TokenKind, prevKind: TokenKind?): Boolean {
        if (kind == TokenKind.DOT || kind == TokenKind.SAFE_DOT || kind == TokenKind.OPERATOR)
            return true
        return when (prevKind) {
            TokenKind.EQ,
            TokenKind.DOT,
            TokenKind.SAFE_DOT,
            TokenKind.OPERATOR,
            TokenKind.LT,
            TokenKind.GT,
            TokenKind.COLON,
            TokenKind.DOUBLE_COLON,
            TokenKind.KW_THROW,
            TokenKind.BANG -> true
            else -> false
        }
    }

    /**
     * Processes an identifier token for direct recursion, callable tracking, labeled loops, and `mockk()`.
     *
     * @param nesting Current enclosing nesting depth.
     * @param prevKind Immediately preceding [TokenKind].
     * @param prevWasThis True when the identifier follows `this.`.
     * @return Effective [TokenKind] produced by consuming the identifier (or labeled loop).
     */
    private fun scoreIdentifierOrCall(
        nesting: Int,
        prevKind: TokenKind?,
        prevWasThis: Boolean
    ): TokenKind {
        val targetName = scorer.functionName
        val matchesSelfName = targetName != null && scorer.tokens.textEquals(targetName)
        val isMockKToken = scorer.forbidDirectMockK && !scorer.suppressed && scorer.tokens.textEquals("mockk")
        val identLine = scorer.tokens.line
        val copiedLen = if (scorer.functionTracker != null)
            scorer.tokens.copyCurrentText(scorer.identScratch)
        else
            0
        val fallbackName = if (scorer.functionTracker != null && copiedLen < 0)
            scorer.tokens.text
        else
            null
        val hadNewline = scorer.tokens.hadNewlineBefore
        scorer.tokens.advance()

        if (scorer.tokens.kind == TokenKind.AT && !scorer.tokens.hadSpaceBefore)
            return scorer.constructs.scoreLabeledLoopIfPresent(nesting)

        val isQualified = prevKind == TokenKind.DOT || prevKind == TokenKind.SAFE_DOT
        val isCallableRef = prevKind == TokenKind.DOUBLE_COLON
        val isCall = isDirectCallFollower()
        checkDirectMockKViolation(isMockKToken, isQualified, isCallableRef, identLine)

        if (isDirectSelfRecursion(matchesSelfName, isCallableRef, isQualified, prevWasThis, isCall)) {
            scorer.addIncrement(identLine, "recursion", nesting = 0)
            return TokenKind.IDENTIFIER
        }

        if (scorer.functionTracker != null && isFunctionReferenceSite(prevKind, isCall, hadNewline)) {
            val name = fallbackName ?: String(scorer.identScratch, 0, copiedLen)
            scorer.functionTracker.recordCall(name)
        }

        return TokenKind.IDENTIFIER
    }

    /**
     * Checks whether a call to the enclosing function name counts as direct recursion.
     *
     * @param matchesSelfName True when the identifier matches [functionName].
     * @param isCallableRef True when preceded by `::`.
     * @param isQualified True when preceded by `.` or `?.`.
     * @param prevWasThis True when qualified specifically by `this.`.
     * @param isCall True when followed by `(` or inline `{`.
     * @return True when a Sonar recursion increment applies.
     */
    private fun isDirectSelfRecursion(
        matchesSelfName: Boolean,
        isCallableRef: Boolean,
        isQualified: Boolean,
        prevWasThis: Boolean,
        isCall: Boolean
    ): Boolean =
        matchesSelfName &&
            !isCallableRef &&
            isCall &&
            (!isQualified || prevWasThis)

    /**
     * Emits a `test-direct-mockk` convention violation when `mockk(...)` or `mockk<...>()` is called.
     *
     * @param isMockKToken True when the identifier was `mockk` and the check is enabled.
     * @param isQualified True when preceded by `.` or `?.`.
     * @param isCallableRef True when preceded by `::`.
     * @param identLine One-based line number of the `mockk` identifier.
     */
    private fun checkDirectMockKViolation(
        isMockKToken: Boolean,
        isQualified: Boolean,
        isCallableRef: Boolean,
        identLine: Int
    ) {
        if (!isMockKToken || isQualified || isCallableRef)
            return
        if (scorer.tokens.kind == TokenKind.LT || scorer.tokens.kind == TokenKind.LPAREN) {
            scorer.collector?.addConvention(
                "test-direct-mockk",
                identLine,
                "Use a *MockKBuilder instead of calling mockk() directly in tests."
            )
        }
    }

    /**
     * Returns whether the token after an identifier opens a direct call or trailing lambda.
     *
     * @return True for `(` or same-line `{`.
     */
    fun isDirectCallFollower(): Boolean =
        scorer.tokens.kind == TokenKind.LPAREN ||
            (scorer.tokens.kind == TokenKind.LBRACE && !scorer.tokens.hadNewlineBefore)

    /**
     * Returns whether an identifier position represents a function call, reference, or infix call.
     *
     * @param prevKind Preceding [TokenKind].
     * @param isCall True when followed by `(` or same-line `{`.
     * @param hadNewline True when a newline preceded the identifier.
     * @return True when [functionTracker] should record the identifier.
     */
    private fun isFunctionReferenceSite(
        prevKind: TokenKind?,
        isCall: Boolean,
        hadNewline: Boolean
    ): Boolean {
        if (isCall || prevKind == TokenKind.DOUBLE_COLON || scorer.tokens.kind == TokenKind.LT)
            return true
        return !hadNewline && isValueToken(prevKind) && isInfixRhsToken(scorer.tokens.kind)
    }

    /**
     * Returns whether [kind] can serve as the left-hand receiver of an infix call.
     *
     * @param kind Preceding [TokenKind].
     * @return True for value-producing tokens.
     */
    private fun isValueToken(kind: TokenKind?): Boolean =
        when (kind) {
            TokenKind.IDENTIFIER,
            TokenKind.LITERAL,
            TokenKind.DOUBLE_BANG,
            TokenKind.RPAREN,
            TokenKind.RBRACKET,
            TokenKind.KW_THIS -> true
            else -> false
        }

    /**
     * Returns whether [kind] can begin the right-hand argument of a same-line infix call.
     *
     * @param kind Following [TokenKind].
     * @return True when [kind] can start an infix argument without a preceding newline.
     */
    private fun isInfixRhsToken(kind: TokenKind): Boolean {
        if (scorer.tokens.hadNewlineBefore)
            return false
        return when (kind) {
            TokenKind.IDENTIFIER,
            TokenKind.LITERAL,
            TokenKind.LPAREN,
            TokenKind.KW_THIS,
            TokenKind.BANG -> true
            else -> false
        }
    }
}
