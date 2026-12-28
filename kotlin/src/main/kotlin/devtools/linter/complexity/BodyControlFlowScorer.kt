package devtools.linter.complexity

internal class BodyControlFlowScorer(private val scorer: BodyComplexityScorer) {
    /**
     * Scores an `if` / `else if` / `else` branch and enforces layout, brace, and condition rules.
     *
     * @param nesting Current enclosing nesting depth.
     * @param isElseIf True when this `if` directly follows `else`.
     * @param chainState Shared brace-justification state across an `if`/`else` chain.
     * @return Updated [BodyComplexityScorer.IfChainState] if any branch used braces, or null.
     */
    fun scoreIf(
        nesting: Int,
        isElseIf: Boolean,
        chainState: BodyComplexityScorer.IfChainState? = null
    ): BodyComplexityScorer.IfChainState? {
        val ifLine = scorer.tokens.line
        val ifHeaderIndent = scorer.tokens.lineIndent
        if (isElseIf)
            scorer.addIncrement(ifLine, "else if", nesting = 0)
        else
            scorer.addIncrement(ifLine, "if", nesting = nesting)

        scorer.tokens.advance()
        val condOperands = if (scorer.tokens.kind == TokenKind.LPAREN)
            scorer.constructs.scoreConditionParenGroup(nesting, scorer.tokens.line)
        else
            0

        val condEndLine = scorer.tokens.previousLine
        val thenStartLine = scorer.tokens.line
        val thenIsBlock = scorer.tokens.kind == TokenKind.LBRACE
        val thenBaseIndent = minOf(ifHeaderIndent, scorer.tokens.lineIndent)
        val reportedOnIfLine = checkThenBranchStart(ifLine, condEndLine, thenStartLine, thenIsBlock)

        var activeChain = chainState
        if (thenIsBlock && isIfElseBracesActive())
            activeChain = activeChain ?: BodyComplexityScorer.IfChainState()
        val branchReturnKey = scoreIfBranch(nesting + 1, "if", activeChain, thenBaseIndent)
        checkSingleLineBlock(thenIsBlock, thenStartLine, scorer.tokens.previousLine, "if")

        val hasElse = scorer.tokens.kind == TokenKind.KW_ELSE
        if (hasElse)
            activeChain = scoreElseClause(
                nesting = nesting,
                ifLine = ifLine,
                thenIsBlock = thenIsBlock,
                thenEndLine = scorer.tokens.previousLine,
                reportedOnIfLine = reportedOnIfLine,
                chainState = activeChain
            )

        if (!isElseIf)
            activeChain?.emitViolations(scorer.collector)
        recordCompletedGuardIfEligible(isElseIf, hasElse, condOperands, branchReturnKey, ifLine)
        return activeChain
    }

    /**
     * Records completed simple `if (...) return` guard metadata for consecutive-guard checks.
     *
     * @param isElseIf True when this `if` directly follows `else`.
     * @param hasElse True when an `else` clause followed the `if` branch.
     * @param condOperands Operand count of the `if` condition.
     * @param branchReturnKey Canonical return key of the `if` branch, or null.
     * @param ifLine One-based line number of the `if` keyword.
     */
    private fun recordCompletedGuardIfEligible(
        isElseIf: Boolean,
        hasElse: Boolean,
        condOperands: Int,
        branchReturnKey: String?,
        ifLine: Int
    ) {
        val eligible = !isElseIf && !hasElse && condOperands > 0
        if (eligible && branchReturnKey != null) {
            scorer.lastCompletedIfLine = ifLine
            scorer.lastCompletedIfOperands = condOperands
            scorer.lastCompletedIfReturnKey = branchReturnKey
        } else {
            scorer.lastCompletedIfReturnKey = null
        }
    }

    /**
     * Checks that a braceless `if` body starts on a separate line from the condition.
     *
     * @param ifLine Line number of the `if` keyword.
     * @param condEndLine Closing line number of the condition header.
     * @param thenStartLine Starting line number of the `if` branch.
     * @param thenIsBlock True when the `if` branch opens with `{`.
     * @return True if a violation was emitted on [ifLine].
     */
    private fun checkThenBranchStart(
        ifLine: Int,
        condEndLine: Int,
        thenStartLine: Int,
        thenIsBlock: Boolean
    ): Boolean {
        if (!isIfElseLayoutActive() || scorer.tokens.kind == TokenKind.EOF)
            return false
        if (!thenIsBlock && thenStartLine == condEndLine) {
            scorer.collector?.addStyle("if-else-layout", ifLine, "'if' branch must be placed on a separate line.")
            return true
        }
        return false
    }

    /**
     * Scores the `else` or `else if` continuation of an `if` statement and enforces layout rules.
     *
     * @param nesting Current enclosing nesting depth.
     * @param ifLine Line number of the paired `if` keyword.
     * @param thenIsBlock True when the `if` branch opened with `{`.
     * @param thenEndLine Ending line number of the `if` branch.
     * @param reportedOnIfLine True when a violation was already reported on [ifLine].
     * @param chainState Shared brace-justification state across the `if`/`else` chain.
     * @return Updated [BodyComplexityScorer.IfChainState] if any branch used braces, or null.
     */
    private fun scoreElseClause(
        nesting: Int,
        ifLine: Int,
        thenIsBlock: Boolean,
        thenEndLine: Int,
        reportedOnIfLine: Boolean,
        chainState: BodyComplexityScorer.IfChainState?
    ): BodyComplexityScorer.IfChainState? {
        val elseLine = scorer.tokens.line
        val elseHeaderIndent = scorer.tokens.lineIndent
        val duplicate = reportedOnIfLine && elseLine == ifLine
        var reportedOnElseLine = false
        if (isIfElseLayoutActive() && !thenIsBlock && elseLine == thenEndLine) {
            reportedOnElseLine = true
            if (!duplicate) {
                scorer.collector?.addStyle(
                    "if-else-layout",
                    elseLine,
                    "'else' must be placed on a separate line from the 'if' body."
                )
            }
        }

        scorer.tokens.advance()
        if (scorer.tokens.kind == TokenKind.KW_IF)
            return scoreIf(nesting, isElseIf = true, chainState = chainState)

        scorer.addIncrement(elseLine, "else", nesting = 0)
        val elseStartLine = scorer.tokens.line
        val elseIsBlock = scorer.tokens.kind == TokenKind.LBRACE
        val elseBaseIndent = minOf(elseHeaderIndent, scorer.tokens.lineIndent)
        if (shouldReportElseBranchLayout(elseIsBlock, elseStartLine, elseLine, duplicate, reportedOnElseLine)) {
            scorer.collector?.addStyle(
                "if-else-layout",
                elseLine,
                "'else' branch must be placed on a separate line."
            )
        }

        var activeChain = chainState
        if (elseIsBlock && isIfElseBracesActive())
            activeChain = activeChain ?: BodyComplexityScorer.IfChainState()
        scoreIfBranch(nesting + 1, "else", activeChain, elseBaseIndent)
        checkSingleLineBlock(elseIsBlock, elseStartLine, scorer.tokens.previousLine, "else")
        return activeChain
    }

    /**
     * Scores an `if`/`else` branch while enforcing braces, indentation, and simple-return extraction.
     *
     * @param nesting Nesting depth inside the branch.
     * @param keyword Branch keyword (`if` or `else`).
     * @param chainState Optional chain state for `if-else-braces`, or null when disabled.
     * @param baseIndent Expected opening indentation if this branch opens `{ ... }`.
     * @return Canonical return key (`__unit__`, `null`, `true`, `false`) for single-return branches.
     */
    private fun scoreIfBranch(
        nesting: Int,
        keyword: String,
        chainState: BodyComplexityScorer.IfChainState?,
        baseIndent: Int
    ): String? {
        if (scorer.tokens.kind != TokenKind.LBRACE)
            return scoreBranch(nesting, baseIndent)
        if (chainState == null)
            return inspectSimpleReturnBlock(nesting, baseIndent)
        return inspectBraceBranch(nesting, keyword, chainState, baseIndent)
    }

    /**
     * Scores a `{ ... }` block without brace-removal tracking and extracts a single simple `return` key.
     *
     * @param nesting Nesting depth inside the block.
     * @param baseIndent Opening header indentation for alignment checks.
     * @return Canonical return key if the block has a single simple `return`, or null.
     */
    private fun inspectSimpleReturnBlock(nesting: Int, baseIndent: Int): String? {
        val openLine = scorer.tokens.line
        val prevCollecting = scorer.collectingConditionOps
        scorer.collectingConditionOps = false
        var statementCount = 0
        var returnKey: String? = null
        var reportedInnerIndent = false
        try {
            scorer.tokens.advance()
            while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RBRACE) {
                if (scorer.tokens.kind == TokenKind.SEMICOLON) {
                    scorer.tokens.advance()
                    continue
                }
                if (scorer.operands.isIndentationActive())
                    reportedInnerIndent = scorer.collector?.checkBlockChildIndent(
                        tokens = scorer.tokens,
                        openLine = openLine,
                        baseIndent = baseIndent,
                        alreadyReported = reportedInnerIndent
                    ) ?: reportedInnerIndent
                statementCount++
                returnKey = stepBlockReturnStatement(nesting, statementCount)
            }
            if (scorer.operands.isIndentationActive())
                scorer.collector?.checkClosingBraceIndent(scorer.tokens, openLine, baseIndent)
            if (scorer.tokens.kind == TokenKind.RBRACE)
                scorer.tokens.advance()
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
        return if (statementCount == 1)
            returnKey
        else
            null
    }

    /**
     * Scores a `{ ... }` `if`/`else` branch and updates [chainState] with candidate or justification.
     *
     * @param nesting Nesting depth inside the block.
     * @param keyword Branch keyword (`if` or `else`).
     * @param chainState Shared brace-justification state for the `if`/`else` chain.
     * @param baseIndent Opening header indentation for alignment checks.
     * @return Canonical return key if the block holds a single simple `return`, or null.
     */
    private fun inspectBraceBranch(
        nesting: Int,
        keyword: String,
        chainState: BodyComplexityScorer.IfChainState,
        baseIndent: Int
    ): String? {
        val openLine = scorer.tokens.line
        val prevCollecting = scorer.collectingConditionOps
        scorer.collectingConditionOps = false
        var statementCount = 0
        var firstStmtStartLine = -1
        var firstStmtEndLine = -1
        var firstStmtRequiresBraces = false
        var returnKey: String? = null
        var reportedInnerIndent = false
        try {
            scorer.tokens.advance()
            while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RBRACE) {
                if (scorer.tokens.kind == TokenKind.SEMICOLON) {
                    scorer.tokens.advance()
                    continue
                }
                if (scorer.operands.isIndentationActive())
                    reportedInnerIndent = scorer.collector?.checkBlockChildIndent(
                        tokens = scorer.tokens,
                        openLine = openLine,
                        baseIndent = baseIndent,
                        alreadyReported = reportedInnerIndent
                    ) ?: reportedInnerIndent
                if (statementCount == 0) {
                    firstStmtStartLine = scorer.tokens.line
                    firstStmtRequiresBraces = isBraceRequiredStatementStart(scorer.tokens.kind)
                }
                statementCount++
                returnKey = stepBlockReturnStatement(nesting, statementCount)
                if (statementCount == 1)
                    firstStmtEndLine = scorer.tokens.previousLine
            }
            if (scorer.operands.isIndentationActive())
                scorer.collector?.checkClosingBraceIndent(scorer.tokens, openLine, baseIndent)
            val closeLine = if (scorer.tokens.kind == TokenKind.RBRACE) {
                val line = scorer.tokens.line
                scorer.tokens.advance()
                line
            } else {
                chainState.justifiesBraces = true
                return null
            }
            recordBraceOutcome(
                chainState = chainState,
                keyword = keyword,
                openLine = openLine,
                closeLine = closeLine,
                statementCount = statementCount,
                firstStmtStartLine = firstStmtStartLine,
                firstStmtEndLine = firstStmtEndLine,
                firstStmtRequiresBraces = firstStmtRequiresBraces
            )
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
        return if (statementCount == 1)
            returnKey
        else
            null
    }

    /**
     * Steps one statement inside a branch block and extracts its return key when [statementCount] is 1.
     *
     * @param nesting Nesting depth inside the block.
     * @param statementCount One-based count of statements processed so far in the block.
     * @return Canonical return key for statement 1 if it is a simple `return`, or null.
     */
    private fun stepBlockReturnStatement(nesting: Int, statementCount: Int): String? {
        if (statementCount == 1 && scorer.tokens.kind == TokenKind.KW_RETURN)
            return scoreReturnAndExtractKey(nesting)
        stepBraceBranchStatement(nesting)
        return null
    }

    /**
     * Consumes one statement inside an inspected `{ ... }` branch while guaranteeing token progress.
     *
     * @param nesting Nesting depth inside the block.
     */
    private fun stepBraceBranchStatement(nesting: Int) {
        val before = scorer.tokens.tokenIndex
        scorer.scoreStatement(nesting)
        if (scorer.tokens.tokenIndex == before)
            scorer.tokens.advance()
    }

    /**
     * Evaluates whether an inspected `{ ... }` branch justifies braces or is a removal candidate.
     *
     * @param chainState Shared brace-justification state for the `if`/`else` chain.
     * @param keyword Branch keyword (`if` or `else`).
     * @param openLine One-based line number of opening `{`.
     * @param closeLine One-based line number of closing `}`.
     * @param statementCount Number of top-level statements inside `{ ... }`.
     * @param firstStmtStartLine Starting line of the first statement.
     * @param firstStmtEndLine Ending line of the first statement.
     * @param firstStmtRequiresBraces True when the statement cannot stand unbraced in `if`/`else`.
     */
    private fun recordBraceOutcome(
        chainState: BodyComplexityScorer.IfChainState,
        keyword: String,
        openLine: Int,
        closeLine: Int,
        statementCount: Int,
        firstStmtStartLine: Int,
        firstStmtEndLine: Int,
        firstStmtRequiresBraces: Boolean
    ) {
        if (statementCount != 1 || firstStmtRequiresBraces || firstStmtStartLine != firstStmtEndLine) {
            chainState.justifiesBraces = true
            return
        }
        if (openLine == closeLine) {
            if (!isIfElseLayoutActive())
                chainState.addCandidate(openLine, keyword)
            return
        }
        if (firstStmtStartLine == openLine + 1 && closeLine == firstStmtEndLine + 1)
            chainState.addCandidate(openLine, keyword)
        else
            chainState.justifiesBraces = true
    }

    /**
     * Returns whether [kind] starts a statement that requires braces inside an `if`/`else` branch.
     *
     * @param kind First [TokenKind] of the branch statement.
     * @return True when removing `{}` would change binding or be invalid Kotlin syntax.
     */
    private fun isBraceRequiredStatementStart(kind: TokenKind): Boolean =
        when (kind) {
            TokenKind.KW_VAL,
            TokenKind.KW_VAR,
            TokenKind.KW_FUN,
            TokenKind.KW_CLASS,
            TokenKind.KW_INTERFACE,
            TokenKind.KW_IF,
            TokenKind.KW_WHEN,
            TokenKind.KW_FOR,
            TokenKind.KW_WHILE,
            TokenKind.KW_DO,
            TokenKind.KW_TRY -> true
            else -> false
        }

    /**
     * Returns whether unnecessary-braces checks on single-line `if`/`else` branches are active.
     *
     * @return True when style checks and `ifElseBraces` are enabled and not suppressed.
     */
    private fun isIfElseBracesActive(): Boolean =
        scorer.styleOptions.enabled && scorer.styleOptions.ifElseBraces && !scorer.suppressed

    /**
     * Checks whether a braceless `else` branch started on the same line as `else` without duplicating.
     *
     * @param elseIsBlock True when `else` opens with `{`.
     * @param elseStartLine Opening line number of the `else` branch.
     * @param elseLine Line number of the `else` keyword.
     * @param duplicate True when a violation was already recorded on the paired `if` line.
     * @param reportedOnElseLine True when a violation was already recorded on [elseLine].
     * @return True when a layout violation should be reported.
     */
    private fun shouldReportElseBranchLayout(
        elseIsBlock: Boolean,
        elseStartLine: Int,
        elseLine: Int,
        duplicate: Boolean,
        reportedOnElseLine: Boolean
    ): Boolean {
        if (!isIfElseLayoutActive() || elseIsBlock || elseStartLine != elseLine)
            return false
        if (duplicate || reportedOnElseLine)
            return false
        return scorer.tokens.kind != TokenKind.EOF
    }

    /**
     * Emits a style violation when an `if` or `else` `{ ... }` block closes on its opening line.
     *
     * @param isBlock True when the branch uses `{ ... }`.
     * @param startLine Opening line number of the branch.
     * @param endLine Closing line number of the branch.
     * @param keyword Control-flow keyword (`if` or `else`).
     */
    private fun checkSingleLineBlock(
        isBlock: Boolean,
        startLine: Int,
        endLine: Int,
        keyword: String
    ) {
        if (!isIfElseLayoutActive() || !isBlock)
            return
        if (endLine == startLine) {
            scorer.collector?.addStyle(
                "if-else-layout",
                startLine,
                "Single-line '$keyword' block must be placed on separate lines."
            )
        }
    }

    /**
     * Returns whether `if`/`else` layout checks are active for the current scope.
     *
     * @return True when style checks and `ifElseLayout` are enabled and not suppressed.
     */
    private fun isIfElseLayoutActive(): Boolean =
        scorer.styleOptions.enabled && scorer.styleOptions.ifElseLayout && !scorer.suppressed

    /**
     * Scores a single control-flow branch (block or single statement) at [nesting].
     *
     * @param nesting Nesting level inside the branch.
     * @param baseIndent Opening header indentation if the branch opens `{ ... }`.
     * @return Canonical return key when the branch is a single simple `return`, or null.
     */
    fun scoreBranch(nesting: Int, baseIndent: Int = scorer.tokens.lineIndent): String? {
        if (scorer.tokens.kind == TokenKind.LBRACE)
            return inspectSimpleReturnBlock(nesting, baseIndent)
        if (scorer.tokens.kind == TokenKind.SEMICOLON) {
            scorer.tokens.advance()
            return null
        }
        if (scorer.tokens.kind == TokenKind.KW_RETURN)
            return scoreReturnAndExtractKey(nesting)
        scorer.scoreStatement(nesting)
        return null
    }

    /**
     * Scores a `return` statement and returns its canonical simple return key if eligible for merging.
     *
     * @param nesting Current enclosing nesting depth.
     * @return `__unit__`, `null`, `true`, `false`, or null when complex or labeled.
     */
    private fun scoreReturnAndExtractKey(nesting: Int): String? {
        scorer.tokens.advance()
        if (scorer.tokens.kind == TokenKind.AT && !scorer.tokens.hadSpaceBefore) {
            skipReturnLabelSuffix()
            if (!scorer.tokens.hadNewlineBefore && !isSimpleReturnEnd(scorer.tokens.kind))
                scorer.scoreExpression(nesting, allowComma = false)
            return null
        }
        if (scorer.tokens.hadNewlineBefore || isSimpleReturnEnd(scorer.tokens.kind))
            return "__unit__"
        val literalKey = matchSimpleReturnLiteral()
        if (literalKey != null) {
            scorer.tokens.advance()
            if (scorer.tokens.hadNewlineBefore || isSimpleReturnEnd(scorer.tokens.kind))
                return literalKey
        }
        scorer.scoreExpression(nesting, allowComma = false)
        return null
    }

    /**
     * Skips a `@label` suffix directly attached to a `return` keyword.
     */
    private fun skipReturnLabelSuffix() {
        scorer.tokens.advance()
        if (scorer.tokens.kind == TokenKind.IDENTIFIER && !scorer.tokens.hadSpaceBefore)
            scorer.tokens.advance()
    }

    /**
     * Matches plain `null`, `true`, or `false` identifier literals at the current token.
     *
     * @return Matching literal key, or null otherwise.
     */
    private fun matchSimpleReturnLiteral(): String? {
        if (scorer.tokens.kind != TokenKind.IDENTIFIER || scorer.tokens.isBacktickIdentifier)
            return null
        return when {
            scorer.tokens.textEquals("null") -> "null"
            scorer.tokens.textEquals("true") -> "true"
            scorer.tokens.textEquals("false") -> "false"
            else -> null
        }
    }

    /**
     * Returns whether [kind] terminates a bare or single-literal `return` without continuing it.
     *
     * @param kind Current [TokenKind].
     * @return True when [kind] closes the `return` statement.
     */
    private fun isSimpleReturnEnd(kind: TokenKind): Boolean =
        kind == TokenKind.EOF ||
            kind == TokenKind.RBRACE ||
            kind == TokenKind.SEMICOLON ||
            kind == TokenKind.KW_ELSE
}
