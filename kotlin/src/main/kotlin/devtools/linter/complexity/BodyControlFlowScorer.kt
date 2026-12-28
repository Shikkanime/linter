package devtools.linter.complexity

/**
 * Scores an `if` / `else if` / `else` branch and enforces layout, brace, and condition rules.
 *
 * @param nesting Current enclosing nesting depth.
 * @param isElseIf True when this `if` directly follows `else`.
 * @param chainState Shared brace-justification state across an `if`/`else` chain.
 * @return Updated [BodyComplexityScorer.IfChainState] if any branch used braces, or null.
 */
internal fun BodyComplexityScorer.scoreIf(
    nesting: Int,
    isElseIf: Boolean,
    chainState: BodyComplexityScorer.IfChainState? = null
): BodyComplexityScorer.IfChainState? {
    val ifLine = tokens.line
    val ifHeaderIndent = tokens.lineIndent
    if (isElseIf)
        addIncrement(ifLine, "else if", nesting = 0)
    else
        addIncrement(ifLine, "if", nesting = nesting)

    tokens.advance()
    val condOperands = if (tokens.kind == TokenKind.LPAREN)
        scoreConditionParenGroup(nesting, tokens.line)
    else
        0

    val condEndLine = tokens.previousLine
    val thenStartLine = tokens.line
    val thenIsBlock = tokens.kind == TokenKind.LBRACE
    val thenBaseIndent = minOf(ifHeaderIndent, tokens.lineIndent)
    val reportedOnIfLine = checkThenBranchStart(ifLine, condEndLine, thenStartLine, thenIsBlock)

    var activeChain = chainState
    if (thenIsBlock && isIfElseBracesActive())
        activeChain = activeChain ?: BodyComplexityScorer.IfChainState()
    val branchReturnKey = scoreIfBranch(nesting + 1, "if", activeChain, thenBaseIndent)
    checkSingleLineBlock(thenIsBlock, thenStartLine, tokens.previousLine, "if")

    val hasElse = tokens.kind == TokenKind.KW_ELSE
    if (hasElse)
        activeChain = scoreElseClause(
            nesting = nesting,
            ifLine = ifLine,
            thenIsBlock = thenIsBlock,
            thenEndLine = tokens.previousLine,
            reportedOnIfLine = reportedOnIfLine,
            chainState = activeChain
        )

    if (!isElseIf)
        activeChain?.emitViolations(collector)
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
internal fun BodyComplexityScorer.recordCompletedGuardIfEligible(
    isElseIf: Boolean,
    hasElse: Boolean,
    condOperands: Int,
    branchReturnKey: String?,
    ifLine: Int
) {
    val eligible = !isElseIf && !hasElse && condOperands > 0
    if (eligible && branchReturnKey != null) {
        lastCompletedIfLine = ifLine
        lastCompletedIfOperands = condOperands
        lastCompletedIfReturnKey = branchReturnKey
    } else {
        lastCompletedIfReturnKey = null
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
internal fun BodyComplexityScorer.checkThenBranchStart(
    ifLine: Int,
    condEndLine: Int,
    thenStartLine: Int,
    thenIsBlock: Boolean
): Boolean {
    if (!isIfElseLayoutActive() || tokens.kind == TokenKind.EOF)
        return false
    if (!thenIsBlock && thenStartLine == condEndLine) {
        collector?.addStyle("if-else-layout", ifLine, "'if' branch must be placed on a separate line.")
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
internal fun BodyComplexityScorer.scoreElseClause(
    nesting: Int,
    ifLine: Int,
    thenIsBlock: Boolean,
    thenEndLine: Int,
    reportedOnIfLine: Boolean,
    chainState: BodyComplexityScorer.IfChainState?
): BodyComplexityScorer.IfChainState? {
    val elseLine = tokens.line
    val elseHeaderIndent = tokens.lineIndent
    val duplicate = reportedOnIfLine && elseLine == ifLine
    var reportedOnElseLine = false
    if (isIfElseLayoutActive() && !thenIsBlock && elseLine == thenEndLine) {
        reportedOnElseLine = true
        if (!duplicate) {
            collector?.addStyle(
                "if-else-layout",
                elseLine,
                "'else' must be placed on a separate line from the 'if' body."
            )
        }
    }

    tokens.advance()
    if (tokens.kind == TokenKind.KW_IF)
        return scoreIf(nesting, isElseIf = true, chainState = chainState)

    addIncrement(elseLine, "else", nesting = 0)
    val elseStartLine = tokens.line
    val elseIsBlock = tokens.kind == TokenKind.LBRACE
    val elseBaseIndent = minOf(elseHeaderIndent, tokens.lineIndent)
    if (shouldReportElseBranchLayout(elseIsBlock, elseStartLine, elseLine, duplicate, reportedOnElseLine)) {
        collector?.addStyle(
            "if-else-layout",
            elseLine,
            "'else' branch must be placed on a separate line."
        )
    }

    var activeChain = chainState
    if (elseIsBlock && isIfElseBracesActive())
        activeChain = activeChain ?: BodyComplexityScorer.IfChainState()
    scoreIfBranch(nesting + 1, "else", activeChain, elseBaseIndent)
    checkSingleLineBlock(elseIsBlock, elseStartLine, tokens.previousLine, "else")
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
internal fun BodyComplexityScorer.scoreIfBranch(
    nesting: Int,
    keyword: String,
    chainState: BodyComplexityScorer.IfChainState?,
    baseIndent: Int
): String? {
    if (tokens.kind != TokenKind.LBRACE)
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
internal fun BodyComplexityScorer.inspectSimpleReturnBlock(nesting: Int, baseIndent: Int): String? {
    val openLine = tokens.line
    val prevCollecting = collectingConditionOps
    collectingConditionOps = false
    var statementCount = 0
    var returnKey: String? = null
    var reportedInnerIndent = false
    try {
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
            if (tokens.kind == TokenKind.SEMICOLON) {
                tokens.advance()
                continue
            }
            if (isIndentationActive())
                reportedInnerIndent = collector?.checkBlockChildIndent(
                    tokens = tokens,
                    openLine = openLine,
                    baseIndent = baseIndent,
                    alreadyReported = reportedInnerIndent
                ) ?: reportedInnerIndent
            statementCount++
            returnKey = stepBlockReturnStatement(nesting, statementCount)
        }
        if (isIndentationActive())
            collector?.checkClosingBraceIndent(tokens, openLine, baseIndent)
        if (tokens.kind == TokenKind.RBRACE)
            tokens.advance()
    } finally {
        collectingConditionOps = prevCollecting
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
internal fun BodyComplexityScorer.inspectBraceBranch(
    nesting: Int,
    keyword: String,
    chainState: BodyComplexityScorer.IfChainState,
    baseIndent: Int
): String? {
    val openLine = tokens.line
    val prevCollecting = collectingConditionOps
    collectingConditionOps = false
    var statementCount = 0
    var firstStmtStartLine = -1
    var firstStmtEndLine = -1
    var firstStmtRequiresBraces = false
    var returnKey: String? = null
    var reportedInnerIndent = false
    try {
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
            if (tokens.kind == TokenKind.SEMICOLON) {
                tokens.advance()
                continue
            }
            if (isIndentationActive())
                reportedInnerIndent = collector?.checkBlockChildIndent(
                    tokens = tokens,
                    openLine = openLine,
                    baseIndent = baseIndent,
                    alreadyReported = reportedInnerIndent
                ) ?: reportedInnerIndent
            if (statementCount == 0) {
                firstStmtStartLine = tokens.line
                firstStmtRequiresBraces = isBraceRequiredStatementStart(tokens.kind)
            }
            statementCount++
            returnKey = stepBlockReturnStatement(nesting, statementCount)
            if (statementCount == 1)
                firstStmtEndLine = tokens.previousLine
        }
        if (isIndentationActive())
            collector?.checkClosingBraceIndent(tokens, openLine, baseIndent)
        val closeLine = if (tokens.kind == TokenKind.RBRACE) {
            val line = tokens.line
            tokens.advance()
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
        collectingConditionOps = prevCollecting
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
internal fun BodyComplexityScorer.stepBlockReturnStatement(nesting: Int, statementCount: Int): String? {
    if (statementCount == 1 && tokens.kind == TokenKind.KW_RETURN)
        return scoreReturnAndExtractKey(nesting)
    stepBraceBranchStatement(nesting)
    return null
}

/**
 * Consumes one statement inside an inspected `{ ... }` branch while guaranteeing token progress.
 *
 * @param nesting Nesting depth inside the block.
 */
internal fun BodyComplexityScorer.stepBraceBranchStatement(nesting: Int) {
    val before = tokens.tokenIndex
    scoreStatement(nesting)
    if (tokens.tokenIndex == before)
        tokens.advance()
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
internal fun BodyComplexityScorer.recordBraceOutcome(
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
internal fun BodyComplexityScorer.isBraceRequiredStatementStart(kind: TokenKind): Boolean =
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
internal fun BodyComplexityScorer.isIfElseBracesActive(): Boolean =
    styleOptions.enabled && styleOptions.ifElseBraces && !suppressed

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
internal fun BodyComplexityScorer.shouldReportElseBranchLayout(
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
    return tokens.kind != TokenKind.EOF
}

/**
 * Emits a style violation when an `if` or `else` `{ ... }` block closes on its opening line.
 *
 * @param isBlock True when the branch uses `{ ... }`.
 * @param startLine Opening line number of the branch.
 * @param endLine Closing line number of the branch.
 * @param keyword Control-flow keyword (`if` or `else`).
 */
internal fun BodyComplexityScorer.checkSingleLineBlock(
    isBlock: Boolean,
    startLine: Int,
    endLine: Int,
    keyword: String
) {
    if (!isIfElseLayoutActive() || !isBlock)
        return
    if (endLine == startLine) {
        collector?.addStyle(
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
internal fun BodyComplexityScorer.isIfElseLayoutActive(): Boolean =
    styleOptions.enabled && styleOptions.ifElseLayout && !suppressed

/**
 * Scores a single control-flow branch (block or single statement) at [nesting].
 *
 * @param nesting Nesting level inside the branch.
 * @param baseIndent Opening header indentation if the branch opens `{ ... }`.
 * @return Canonical return key when the branch is a single simple `return`, or null.
 */
internal fun BodyComplexityScorer.scoreBranch(nesting: Int, baseIndent: Int = tokens.lineIndent): String? {
    if (tokens.kind == TokenKind.LBRACE)
        return inspectSimpleReturnBlock(nesting, baseIndent)
    if (tokens.kind == TokenKind.SEMICOLON) {
        tokens.advance()
        return null
    }
    if (tokens.kind == TokenKind.KW_RETURN)
        return scoreReturnAndExtractKey(nesting)
    scoreStatement(nesting)
    return null
}

/**
 * Scores a `return` statement and returns its canonical simple return key if eligible for merging.
 *
 * @param nesting Current enclosing nesting depth.
 * @return `__unit__`, `null`, `true`, `false`, or null when complex or labeled.
 */
internal fun BodyComplexityScorer.scoreReturnAndExtractKey(nesting: Int): String? {
    tokens.advance()
    if (tokens.kind == TokenKind.AT && !tokens.hadSpaceBefore) {
        skipReturnLabelSuffix()
        if (!tokens.hadNewlineBefore && !isSimpleReturnEnd(tokens.kind))
            scoreExpression(nesting, allowComma = false)
        return null
    }
    if (tokens.hadNewlineBefore || isSimpleReturnEnd(tokens.kind))
        return "__unit__"
    val literalKey = matchSimpleReturnLiteral()
    if (literalKey != null) {
        tokens.advance()
        if (tokens.hadNewlineBefore || isSimpleReturnEnd(tokens.kind))
            return literalKey
    }
    scoreExpression(nesting, allowComma = false)
    return null
}

/**
 * Skips a `@label` suffix directly attached to a `return` keyword.
 */
internal fun BodyComplexityScorer.skipReturnLabelSuffix() {
    tokens.advance()
    if (tokens.kind == TokenKind.IDENTIFIER && !tokens.hadSpaceBefore)
        tokens.advance()
}

/**
 * Matches plain `null`, `true`, or `false` identifier literals at the current token.
 *
 * @return Matching literal key, or null otherwise.
 */
internal fun BodyComplexityScorer.matchSimpleReturnLiteral(): String? {
    if (tokens.kind != TokenKind.IDENTIFIER || tokens.isBacktickIdentifier)
        return null
    return when {
        tokens.textEquals("null") -> "null"
        tokens.textEquals("true") -> "true"
        tokens.textEquals("false") -> "false"
        else -> null
    }
}

/**
 * Returns whether [kind] terminates a bare or single-literal `return` without continuing it.
 *
 * @param kind Current [TokenKind].
 * @return True when [kind] closes the `return` statement.
 */
internal fun BodyComplexityScorer.isSimpleReturnEnd(kind: TokenKind): Boolean =
    kind == TokenKind.EOF ||
        kind == TokenKind.RBRACE ||
        kind == TokenKind.SEMICOLON ||
        kind == TokenKind.KW_ELSE
