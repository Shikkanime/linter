package devtools.linter.complexity

internal class BodyOperandScorer(private val scorer: BodyComplexityScorer) {
    /**
     * Scans one operand between logical `&&`/`||` operators at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     * @param inheritedOp Inherited logical operator, if any.
     * @param allowComma Whether commas are part of this operand.
     * @param stopAtAccessor Whether to stop before a newline-starting accessor.
     * @return Effective trailing operator kind, or null.
     */
    fun scoreOperandChain(
        nesting: Int,
        inheritedOp: TokenKind?,
        allowComma: Boolean,
        stopAtAccessor: Boolean
    ): TokenKind? {
        val state = BodyComplexityScorer.OperandState(lastOp = inheritedOp)
        while (scorer.tokens.kind != TokenKind.EOF) {
            val shouldStop = scorer.identifiers.shouldStopExpression(
                kind = scorer.tokens.kind,
                consumedAny = state.consumedAny,
                prevKind = state.prevKind,
                allowComma = allowComma,
                stopAtAccessor = stopAtAccessor,
                inTypeArgs = state.typeArgDepth > 0
            )
            if (shouldStop)
                break
            if (stepOperandToken(nesting, state))
                return state.lastOp
        }
        return state.lastOp
    }

    /**
     * Advances a single token inside an operand chain.
     *
     * @param nesting Current enclosing nesting depth.
     * @param state Mutable operand scanning state.
     * @return True when a labeled loop completed the operand.
     */
    private fun stepOperandToken(
        nesting: Int,
        state: BodyComplexityScorer.OperandState
    ): Boolean {
        if (scorer.tokens.hadNewlineBefore && isIndentationActive())
            scorer.collector?.checkLineIndentation(scorer.tokens)
        if (stepControlOrScopedOperand(nesting, state))
            return false
        return stepPrimaryOperand(nesting, state)
    }

    /**
     * Handles control-flow, jump, or template tokens starting an operand.
     *
     * @param nesting Current enclosing nesting depth.
     * @param state Mutable operand scanning state.
     * @return True when a scoped/control operand was consumed.
     */
    private fun stepControlOrScopedOperand(
        nesting: Int,
        state: BodyComplexityScorer.OperandState
    ): Boolean {
        when (scorer.tokens.kind) {
            TokenKind.KW_IF -> scorer.controlFlow.scoreIf(nesting, isElseIf = false)
            TokenKind.KW_WHEN -> scorer.constructs.scoreWhen(nesting)
            TokenKind.KW_TRY -> scorer.constructs.scoreTry(nesting)
            TokenKind.KW_FUN -> scorer.constructs.scoreNestedFunction(nesting)
            TokenKind.KW_OBJECT -> scorer.constructs.scoreObjectLiteral(nesting)
            TokenKind.KW_BREAK -> scorer.constructs.scoreJump("break")
            TokenKind.KW_CONTINUE -> scorer.constructs.scoreJump("continue")
            TokenKind.TEMPLATE_START -> scorer.constructs.scoreTemplateExpression(nesting)
            else -> return false
        }
        state.resetChain()
        state.prevKind = TokenKind.LITERAL
        state.prevWasThis = false
        state.consumedAny = true
        return true
    }

    /**
     * Handles primary tokens, groups, calls, and qualified selectors inside an operand.
     *
     * @param nesting Current enclosing nesting depth.
     * @param state Mutable operand scanning state.
     * @return True when a labeled loop completed the operand.
     */
    private fun stepPrimaryOperand(
        nesting: Int,
        state: BodyComplexityScorer.OperandState
    ): Boolean {
        val kind = scorer.tokens.kind
        when (kind) {
            TokenKind.KW_RETURN -> {
                state.resetChain()
                scorer.constructs.scoreReturnOrLabel()
            }
            TokenKind.BANG -> {
                state.resetChain()
                stepBangOperand(nesting)
            }
            TokenKind.DOUBLE_BANG -> {
                state.lastCalleeWasZeroArg = false
                scorer.tokens.advance()
            }
            TokenKind.LPAREN -> stepParenOperand(nesting, state)
            TokenKind.LBRACE -> scoreLambda(nesting + 1, state)
            TokenKind.LBRACKET -> {
                state.lastCalleeWasZeroArg = false
                state.chainHasBareReceiver = false
                scorer.constructs.scoreBracketGroup(nesting)
            }
            TokenKind.IDENTIFIER -> return scorer.identifiers.stepIdentifierOperand(nesting, state)
            TokenKind.KW_THIS -> return stepThisOperand(state)
            TokenKind.DOT, TokenKind.SAFE_DOT -> return stepDotOperand(kind, state)
            else -> stepOtherPrimaryOperand(kind, state)
        }
        state.prevKind = scorer.identifiers.resolvedPrevKind(kind)
        state.prevWasThis = false
        state.consumedAny = true
        return false
    }

    /**
     * Consumes a `this` expression receiver and resets any preceding call chain.
     *
     * @param state Mutable operand scanning state.
     * @return Always false.
     */
    private fun stepThisOperand(state: BodyComplexityScorer.OperandState): Boolean {
        state.resetChain()
        state.chainHasBareReceiver = true
        scorer.tokens.advance()
        state.prevKind = TokenKind.KW_THIS
        state.prevWasThis = true
        state.consumedAny = true
        return false
    }

    /**
     * Consumes `.` or `?.` and records dot line info for same-line chained-call checks.
     *
     * @param kind Current selector token kind (`DOT` or `SAFE_DOT`).
     * @param state Mutable operand scanning state.
     * @return Always false.
     */
    private fun stepDotOperand(
        kind: TokenKind,
        state: BodyComplexityScorer.OperandState
    ): Boolean {
        val keepThis = state.prevKind == TokenKind.KW_THIS
        if (state.typeArgDepth == 0) {
            state.pendingDotLine = scorer.tokens.line
            state.pendingDotNewline = scorer.tokens.hadNewlineBefore
            state.pendingGenericCall = false
            state.lastCalleeWasZeroArg = false
        }
        scorer.tokens.advance()
        state.prevKind = kind
        state.prevWasThis = keepThis
        state.consumedAny = true
        return false
    }

    /**
     * Consumes type-argument delimiters, literals, or operators inside an operand chain.
     *
     * @param kind Current [TokenKind].
     * @param state Mutable operand scanning state.
     */
    private fun stepOtherPrimaryOperand(
        kind: TokenKind,
        state: BodyComplexityScorer.OperandState
    ) {
        when (kind) {
            TokenKind.LT -> stepGenericOpenOrOperator(state)
            TokenKind.GT -> stepGenericCloseOrOperator(state)
            else -> {
                if (state.typeArgDepth == 0)
                    state.resetChain()
                scorer.tokens.advance()
            }
        }
    }

    /**
     * Handles `<` either as opening generic call type arguments or as a comparison operator.
     *
     * @param state Mutable operand scanning state.
     */
    private fun stepGenericOpenOrOperator(state: BodyComplexityScorer.OperandState) {
        if (state.pendingGenericCall || state.typeArgDepth > 0)
            state.typeArgDepth++
        else
            state.resetChain()
        scorer.tokens.advance()
    }

    /**
     * Handles `>` either closing generic call type arguments or as a comparison operator.
     *
     * @param state Mutable operand scanning state.
     */
    private fun stepGenericCloseOrOperator(state: BodyComplexityScorer.OperandState) {
        if (state.typeArgDepth <= 0) {
            state.resetChain()
            scorer.tokens.advance()
            return
        }
        state.typeArgDepth--
        scorer.tokens.advance()
        if (state.typeArgDepth == 0 && state.pendingGenericCall)
            finalizeGenericCallAfterClose(state)
    }

    /**
     * Updates chained-call and consecutive-filter state after closing a generic call's type arguments.
     *
     * @param state Mutable operand scanning state.
     */
    private fun finalizeGenericCallAfterClose(state: BodyComplexityScorer.OperandState) {
        if (scorer.identifiers.isDirectCallFollower()) {
            if (state.chainHasCall && !state.pendingGenericCallBrokeLine)
                reportChainedCall(state.pendingGenericCallDotLine)
            else if (!state.chainHasCall && state.chainHasBareReceiver && state.pendingGenericCallBrokeLine)
                reportLeadingChainedCallNewline(state.pendingGenericCallDotLine)
            if (state.pendingGenericIsFilter && state.lastCallWasFilter)
                reportConsecutiveFilter(state.pendingGenericCallLine)
            state.chainHasCall = true
            state.lastCallWasFilter = state.pendingGenericIsFilter
            state.pendingTrailingFilter =
                state.pendingGenericIsFilter &&
                    scorer.tokens.kind == TokenKind.LBRACE &&
                    !scorer.tokens.hadNewlineBefore
        } else {
            state.lastCallWasFilter = false
            state.pendingTrailingFilter = false
        }
        state.chainHasBareReceiver = false
        state.pendingGenericCall = false
    }

    /**
     * Scores a `{ ... }` lambda expression while checking `method-reference`, `filter-not-null`,
     * and indentation rules.
     *
     * @param nesting Nesting depth inside the lambda block.
     * @param state Enclosing operand chain state.
     */
    private fun scoreLambda(nesting: Int, state: BodyComplexityScorer.OperandState) {
        val isTrailing = isTrailingLambdaFollower(state.prevKind)
        if (!isTrailing)
            state.resetChain()
        val isFilterLambda = isTrailing && state.pendingTrailingFilter
        state.pendingTrailingFilter = false
        val allowImplicitIt = !state.lastCalleeWasZeroArg
        state.lastCalleeWasZeroArg = false
        val tracker = scorer.methodRefTracker
        val checkRef = isMethodReferenceActive()
        val checkFilterNull = isFilterLambda && isFilterNotNullActive()
        val baseIndent = scorer.tokens.lineIndent
        if ((!checkRef && !checkFilterNull) || tracker == null) {
            scorer.scoreBlock(nesting, baseIndent)
            return
        }
        val savedDepth = tracker.enterLambda(
            tokens = scorer.tokens,
            lambdaLine = scorer.tokens.line,
            allowImplicitIt = allowImplicitIt,
            checkMethodReference = checkRef,
            checkFilterNotNull = checkFilterNull
        )
        try {
            scorer.scoreDelimitedBlock(
                nesting = nesting,
                openLine = scorer.tokens.line,
                baseIndent = baseIndent,
                lambdaTracker = tracker,
                isLambda = true
            )
        } finally {
            tracker.restoreDepth(scorer.tokens, savedDepth)
        }
    }

    /**
     * Returns whether [prevKind] attaches a trailing lambda directly to a call chain.
     *
     * @param prevKind Immediately preceding [TokenKind], or null.
     * @return True for `name { ... }`, `name(...) { ... }`, or `name<...> { ... }`.
     */
    private fun isTrailingLambdaFollower(prevKind: TokenKind?): Boolean =
        prevKind == TokenKind.IDENTIFIER ||
            prevKind == TokenKind.RPAREN ||
            prevKind == TokenKind.GT

    /**
     * Returns whether lambda-to-method-reference checks are enabled in this scope.
     *
     * @return True when style checks, `methodReference`, and [methodRefTracker] are active.
     */
    fun isMethodReferenceActive(): Boolean =
        scorer.styleOptions.enabled &&
            scorer.styleOptions.methodReference &&
            !scorer.suppressed &&
            scorer.methodRefTracker != null

    /**
     * Returns whether redundant non-null `.filter` checks are active in this scope.
     *
     * @return True when style checks, `filterNotNull`, and [methodRefTracker] are active.
     */
    private fun isFilterNotNullActive(): Boolean =
        scorer.styleOptions.enabled &&
            scorer.styleOptions.filterNotNull &&
            !scorer.suppressed &&
            scorer.methodRefTracker != null

    /**
     * Returns whether consecutive-`.filter` checks are active in this scope.
     *
     * @return True when style checks and `consecutiveFilter` are enabled and not suppressed.
     */
    private fun isConsecutiveFilterActive(): Boolean =
        scorer.styleOptions.enabled && scorer.styleOptions.consecutiveFilter && !scorer.suppressed

    /**
     * Returns whether source indentation checks are active in this scope.
     *
     * @return True when style checks and `indentation` are enabled and not suppressed.
     */
    fun isIndentationActive(): Boolean =
        scorer.styleOptions.enabled && scorer.styleOptions.indentation && !scorer.suppressed

    /**
     * Returns whether chained-call-newline checks are enabled in this scope.
     *
     * @return True when style checks and `chainedCallNewLine` are enabled and not suppressed.
     */
    private fun isChainedCallNewlineActive(): Boolean =
        scorer.styleOptions.enabled && scorer.styleOptions.chainedCallNewLine && !scorer.suppressed

    /**
     * Emits a `consecutive-filter` violation when a `.filter` call directly follows another `.filter`.
     *
     * @param filterLine One-based line number of the redundant `.filter` identifier.
     */
    fun reportConsecutiveFilter(filterLine: Int) {
        if (!isConsecutiveFilterActive() || filterLine <= 0)
            return
        scorer.collector?.addStyle(
            "consecutive-filter",
            filterLine,
            "Merge consecutive '.filter' calls into a single '.filter' predicate."
        )
    }

    /**
     * Reports a `chained-call-newline` violation once per line when [dotLine] is eligible.
     *
     * @param dotLine One-based line number of the selector triggering the violation.
     */
    fun reportChainedCall(dotLine: Int) {
        if (!isChainedCallNewlineActive() || dotLine <= 0 || dotLine == scorer.lastChainedCallViolationLine)
            return
        scorer.lastChainedCallViolationLine = dotLine
        scorer.collector?.addStyle(
            "chained-call-newline",
            dotLine,
            "Place each chained function call after the first on a new line."
        )
    }

    /**
     * Reports a `chained-call-newline` violation when the first call on a bare receiver starts on a new line.
     *
     * @param dotLine One-based line number of the selector triggering the violation.
     */
    fun reportLeadingChainedCallNewline(dotLine: Int) {
        if (!isChainedCallNewlineActive() || dotLine <= 0 || dotLine == scorer.lastChainedCallViolationLine)
            return
        scorer.lastChainedCallViolationLine = dotLine
        scorer.collector?.addStyle(
            "chained-call-newline",
            dotLine,
            "Keep the first function call on the same line as its receiver."
        )
    }

    /**
     * Consumes a unary `!` operator and any immediately following parenthesized group.
     *
     * @param nesting Current enclosing nesting depth.
     */
    private fun stepBangOperand(nesting: Int) {
        scorer.tokens.advance()
        if (scorer.tokens.kind == TokenKind.LPAREN)
            scorer.constructs.scoreParenGroup(nesting, inheritedOp = null)
    }

    /**
     * Scores a `(...)` group while isolating call arguments from enclosing `if`/`while` operand counts.
     *
     * @param nesting Current enclosing nesting depth.
     * @param state Mutable operand scanning state.
     */
    private fun stepParenOperand(nesting: Int, state: BodyComplexityScorer.OperandState) {
        val grouping = isGroupingParen(state.prevKind)
        if (grouping)
            state.resetChain()
        else
            state.pendingTrailingFilter = false
        val passInherited = if (state.prevKind == null || state.prevKind == TokenKind.EQ)
            state.lastOp
        else
            null
        val prevCollecting = scorer.collectingConditionOps
        if (!grouping)
            scorer.collectingConditionOps = false
        val innerOp = try {
            scorer.constructs.scoreParenGroup(nesting, inheritedOp = passInherited)
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
        if (passInherited != null || !state.consumedAny)
            state.lastOp = innerOp ?: state.lastOp
    }

    /**
     * Returns whether `(` following [prevKind] is a boolean grouping parenthesis rather than a call.
     *
     * @param prevKind Immediately preceding [TokenKind], or null at expression start.
     * @return True when the parenthesized group contributes to an enclosing boolean condition.
     */
    private fun isGroupingParen(prevKind: TokenKind?): Boolean =
        when (prevKind) {
            null,
            TokenKind.EQ,
            TokenKind.OPERATOR,
            TokenKind.BANG,
            TokenKind.COLON,
            TokenKind.KW_RETURN,
            TokenKind.KW_THROW -> true
            else -> false
        }
}
