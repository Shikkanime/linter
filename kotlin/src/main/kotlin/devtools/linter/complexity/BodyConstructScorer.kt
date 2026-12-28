package devtools.linter.complexity

/**
 * Scores a `when` expression/statement and all its entries at [nesting].
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreWhen(nesting: Int) {
    val headerIndent = tokens.lineIndent
    addIncrement(tokens.line, "when", nesting = nesting)
    val prevCollecting = collectingConditionOps
    collectingConditionOps = false
    try {
        tokens.advance()
        if (tokens.kind == TokenKind.LPAREN)
            scoreParenGroup(nesting, inheritedOp = null)
        if (tokens.kind != TokenKind.LBRACE)
            return

        val openLine = tokens.line
        val baseIndent = minOf(headerIndent, tokens.lineIndent)
        var reportedInnerIndent = false
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
            if (isIndentationActive())
                reportedInnerIndent = collector?.checkBlockChildIndent(
                    tokens = tokens,
                    openLine = openLine,
                    baseIndent = baseIndent,
                    alreadyReported = reportedInnerIndent
                ) ?: reportedInnerIndent
            stepWhenBody(nesting + 1)
        }
        if (isIndentationActive())
            collector?.checkClosingBraceIndent(tokens, openLine, baseIndent)
        if (tokens.kind == TokenKind.RBRACE)
            tokens.advance()
    } finally {
        collectingConditionOps = prevCollecting
    }
}

/**
 * Processes one entry inside a `when` body and guarantees token progress.
 *
 * @param entryNesting Nesting depth inside `when` branches.
 */
internal fun BodyComplexityScorer.stepWhenBody(entryNesting: Int) {
    val before = tokens.tokenIndex
    scoreWhenEntry(entryNesting)
    if (tokens.tokenIndex == before)
        tokens.advance()
}

/**
 * Scores a single `when` branch header and arrow target at [entryNesting].
 *
 * @param entryNesting Nesting depth inside the `when` branch.
 */
internal fun BodyComplexityScorer.scoreWhenEntry(entryNesting: Int) {
    while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
        val before = tokens.tokenIndex
        if (stepWhenEntry(entryNesting))
            return
        if (tokens.tokenIndex == before)
            tokens.advance()
    }
}

/**
 * Advances one condition/guard/arrow step of a `when` entry.
 *
 * @param entryNesting Nesting depth inside the `when` branch.
 * @return True once the `->` branch has finished.
 */
internal fun BodyComplexityScorer.stepWhenEntry(entryNesting: Int): Boolean {
    if (tokens.kind == TokenKind.ARROW) {
        tokens.advance()
        scoreBranch(entryNesting)
        if (tokens.kind == TokenKind.SEMICOLON)
            tokens.advance()
        return true
    }
    if (tokens.kind == TokenKind.KW_ELSE) {
        tokens.advance()
        return false
    }
    if (tokens.kind == TokenKind.KW_IF) {
        tokens.advance()
        scoreLogicalChain(entryNesting, inheritedOp = null, allowComma = false)
        return false
    }
    scoreLogicalChain(entryNesting, inheritedOp = null, allowComma = true)
    if (tokens.kind == TokenKind.COMMA) {
        tokens.advance()
        return false
    }
    return tokens.kind != TokenKind.ARROW && tokens.kind != TokenKind.KW_IF
}

/**
 * Scores a `for` or `while` loop header and body at [nesting].
 *
 * @param nesting Current enclosing nesting depth.
 * @param reason Complexity increment label (`for` or `while`).
 */
internal fun BodyComplexityScorer.scoreLoopWithHeader(nesting: Int, reason: String) {
    val headerIndent = tokens.lineIndent
    addIncrement(tokens.line, reason, nesting = nesting)
    tokens.advance()

    if (tokens.kind == TokenKind.LPAREN) {
        if (reason == "while")
            scoreConditionParenGroup(nesting, tokens.line)
        else
            scoreParenGroup(nesting, inheritedOp = null)
    }

    scoreBranch(nesting + 1, minOf(headerIndent, tokens.lineIndent))
}

/**
 * Scores a `do-while` loop body and trailing `while` condition at [nesting].
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreDoWhile(nesting: Int) {
    val headerIndent = tokens.lineIndent
    addIncrement(tokens.line, "do-while", nesting = nesting)
    tokens.advance()

    scoreBranch(nesting + 1, headerIndent)

    if (tokens.kind == TokenKind.KW_WHILE) {
        tokens.advance()
        if (tokens.kind == TokenKind.LPAREN)
            scoreConditionParenGroup(nesting, tokens.line)
    }
}

/**
 * Scores a parenthesized `if` or `while` condition and checks its boolean operand count.
 *
 * @param nesting Current enclosing nesting depth.
 * @param condLine Line number where the condition opens.
 * @return Total number of boolean operands in this condition.
 */
internal fun BodyComplexityScorer.scoreConditionParenGroup(nesting: Int, condLine: Int): Int {
    val prevCollecting = collectingConditionOps
    val prevCount = conditionOpCount
    collectingConditionOps = true
    conditionOpCount = 0
    try {
        scoreParenGroup(nesting, inheritedOp = null)
        val maxOps = styleOptions.maxConditionOperands
        val totalOperands = 1 + conditionOpCount
        if (isConditionStyleActive(maxOps) && totalOperands > maxOps) {
            collector?.addStyle(
                "condition-operands",
                condLine,
                "Condition has $totalOperands operands (max $maxOps); " +
                    "extract it into a dedicated function."
            )
        }
        return totalOperands
    } finally {
        collectingConditionOps = prevCollecting
        conditionOpCount = prevCount
    }
}

/**
 * Returns whether boolean condition operand checks are active for the current scope.
 *
 * @param maxOps Configured maximum operand threshold.
 * @return True when style checks are enabled, [maxOps] is positive, and not suppressed.
 */
internal fun BodyComplexityScorer.isConditionStyleActive(maxOps: Int): Boolean =
    styleOptions.enabled && maxOps > 0 && !suppressed

/**
 * Scores `try`, `catch`, and `finally` blocks at [nesting].
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreTry(nesting: Int) {
    val tryIndent = tokens.lineIndent
    val prevCollecting = collectingConditionOps
    collectingConditionOps = false
    try {
        tokens.advance()
        if (tokens.kind == TokenKind.LBRACE)
            scoreBlock(nesting, tryIndent)

        while (tokens.kind == TokenKind.KW_CATCH) {
            val catchIndent = tokens.lineIndent
            addIncrement(tokens.line, "catch", nesting = nesting)
            tokens.advance()
            if (tokens.kind == TokenKind.LPAREN)
                scoreParenGroup(nesting, inheritedOp = null)
            if (tokens.kind == TokenKind.LBRACE)
                scoreBlock(nesting + 1, minOf(catchIndent, tokens.lineIndent))
        }

        if (tokens.kind == TokenKind.KW_FINALLY) {
            val finallyIndent = tokens.lineIndent
            tokens.advance()
            if (tokens.kind == TokenKind.LBRACE)
                scoreBlock(nesting, finallyIndent)
        }
    } finally {
        collectingConditionOps = prevCollecting
    }
}

/**
 * Scores a nested local or anonymous function at `nesting + 1`.
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreNestedFunction(nesting: Int) {
    val headerIndent = tokens.lineIndent
    val savedName = functionName
    val prevCollecting = collectingConditionOps
    functionName = null
    collectingConditionOps = false
    try {
        tokens.advance()
        skipNestedFunctionHeader(nesting + 1)
        if (tokens.kind == TokenKind.LBRACE) {
            scoreBlock(nesting + 1, minOf(headerIndent, tokens.lineIndent))
        } else if (tokens.kind == TokenKind.EQ) {
            tokens.advance()
            scoreExpression(nesting + 1, allowComma = false)
        }
    } finally {
        functionName = savedName
        collectingConditionOps = prevCollecting
    }
}

/**
 * Skips a nested function signature while scoring any default parameter expressions.
 *
 * @param bodyNesting Nesting depth used for default-value expressions.
 */
internal fun BodyComplexityScorer.skipNestedFunctionHeader(bodyNesting: Int) {
    while (tokens.kind != TokenKind.EOF) {
        if (tokens.kind == TokenKind.LBRACE || tokens.kind == TokenKind.EQ)
            return
        if (tokens.kind == TokenKind.RBRACE || tokens.kind == TokenKind.SEMICOLON)
            return
        if (tokens.kind == TokenKind.LPAREN)
            scoreParenGroup(bodyNesting, inheritedOp = null)
        else
            tokens.advance()
    }
}

/**
 * Scores an anonymous `object` literal expression at `nesting + 1`.
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreObjectLiteral(nesting: Int) {
    val headerIndent = tokens.lineIndent
    val savedName = functionName
    val prevCollecting = collectingConditionOps
    functionName = null
    collectingConditionOps = false
    try {
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.LBRACE) {
            when (tokens.kind) {
                TokenKind.LPAREN -> scoreParenGroup(nesting + 1, inheritedOp = null)
                TokenKind.RBRACE, TokenKind.SEMICOLON -> return
                else -> tokens.advance()
            }
        }
        if (tokens.kind == TokenKind.LBRACE)
            scoreBlock(nesting + 1, minOf(headerIndent, tokens.lineIndent))
    } finally {
        functionName = savedName
        collectingConditionOps = prevCollecting
    }
}

/**
 * Scores a chain of `&&`/`||` operands and checks multi-operand line layout.
 *
 * @param nesting Current enclosing nesting depth.
 * @param inheritedOp Logical operator inherited from an enclosing expression, if any.
 * @param allowComma Whether commas are consumed inside this expression.
 * @param stopAtAccessor Whether to stop at a newline-starting `get`/`set` accessor.
 * @return Last logical operator kind encountered in the chain, or null.
 */
internal fun BodyComplexityScorer.scoreLogicalChain(
    nesting: Int,
    inheritedOp: TokenKind?,
    allowComma: Boolean,
    stopAtAccessor: Boolean = false
): TokenKind? {
    val chainStartLine = tokens.line
    var lastOp = scoreOperandChain(
        nesting = nesting,
        inheritedOp = inheritedOp,
        allowComma = allowComma,
        stopAtAccessor = stopAtAccessor
    )
    var directOps = 0
    var prevOperandEndLine = tokens.previousLine
    var hasSameLineOperands = false
    val isConditionRoot = collectingConditionOps

    while (tokens.kind == TokenKind.ANDAND || tokens.kind == TokenKind.OROR) {
        directOps++
        if (isConditionRoot)
            conditionOpCount++
        lastOp = recordLogicalOperator(lastOp)
        tokens.advance()
        if (tokens.line == prevOperandEndLine)
            hasSameLineOperands = true
        val rightLast = scoreOperandChain(
            nesting = nesting,
            inheritedOp = lastOp,
            allowComma = allowComma,
            stopAtAccessor = stopAtAccessor
        )
        prevOperandEndLine = tokens.previousLine
        if (rightLast != null)
            lastOp = rightLast
    }
    checkChainOperandLayout(isConditionRoot, directOps, hasSameLineOperands, chainStartLine)
    return lastOp
}

/**
 * Records a Sonar complexity increment whenever the logical operator kind changes.
 *
 * @param lastOp Previous logical operator kind in the chain, or null.
 * @return Current logical operator [TokenKind].
 */
internal fun BodyComplexityScorer.recordLogicalOperator(lastOp: TokenKind?): TokenKind {
    val opKind = tokens.kind
    if (opKind != lastOp) {
        val symbol = if (opKind == TokenKind.ANDAND)
            "&&"
        else
            "||"
        addIncrement(tokens.line, symbol, nesting = 0)
    }
    return opKind
}

/**
 * Emits a `condition-operands` style violation when a multi-operand expression shares lines.
 *
 * @param isConditionRoot True when already tracked by an enclosing `if`/`while` condition.
 * @param directOps Count of `&&`/`||` operators in the chain.
 * @param hasSameLineOperands True if consecutive operands share a source line.
 * @param chainStartLine Starting line number of the boolean chain.
 */
internal fun BodyComplexityScorer.checkChainOperandLayout(
    isConditionRoot: Boolean,
    directOps: Int,
    hasSameLineOperands: Boolean,
    chainStartLine: Int
) {
    if (isConditionRoot || !hasSameLineOperands)
        return
    val maxOps = styleOptions.maxConditionOperands
    val totalOperands = 1 + directOps
    if (isConditionStyleActive(maxOps) && totalOperands > maxOps) {
        collector?.addStyle(
            "condition-operands",
            chainStartLine,
            "Boolean expression with $totalOperands operands (max $maxOps) " +
                "must place one operand per line."
        )
    }
}

/**
 * Scores a `for`, `while`, or `do-while` loop immediately following an `identifier@` label.
 *
 * @param nesting Current enclosing nesting depth.
 * @return Loop keyword [TokenKind] when matched, or [TokenKind.IDENTIFIER].
 */
internal fun BodyComplexityScorer.scoreLabeledLoopIfPresent(nesting: Int): TokenKind {
    tokens.advance()
    return when (tokens.kind) {
        TokenKind.KW_FOR -> {
            scoreLoopWithHeader(nesting, "for")
            TokenKind.KW_FOR
        }
        TokenKind.KW_WHILE -> {
            scoreLoopWithHeader(nesting, "while")
            TokenKind.KW_WHILE
        }
        TokenKind.KW_DO -> {
            scoreDoWhile(nesting)
            TokenKind.KW_DO
        }
        else -> TokenKind.IDENTIFIER
    }
}

/**
 * Scores `break` or `continue` and records an increment when targeting an explicit `@label`.
 *
 * @param keyword Jump keyword (`break` or `continue`).
 */
internal fun BodyComplexityScorer.scoreJump(keyword: String) {
    val jumpLine = tokens.line
    tokens.advance()
    if (tokens.kind == TokenKind.AT && !tokens.hadSpaceBefore) {
        tokens.advance()
        if (tokens.kind == TokenKind.IDENTIFIER && !tokens.hadSpaceBefore) {
            addIncrement(jumpLine, "$keyword@${tokens.text}", nesting = 0)
            tokens.advance()
        }
    }
}

/**
 * Consumes a `return` or labeled `return@label` expression prefix.
 */
internal fun BodyComplexityScorer.scoreReturnOrLabel() {
    tokens.advance()
    if (tokens.kind == TokenKind.AT && !tokens.hadSpaceBefore) {
        tokens.advance()
        if (tokens.kind == TokenKind.IDENTIFIER && !tokens.hadSpaceBefore)
            tokens.advance()
    }
}

/**
 * Scores a balanced `(...)` expression or argument list and returns its single-entry operator.
 *
 * @param nesting Current enclosing nesting depth.
 * @param inheritedOp Logical operator inherited from an enclosing grouping context.
 * @return Logical operator for single-entry groups, or null.
 */
internal fun BodyComplexityScorer.scoreParenGroup(nesting: Int, inheritedOp: TokenKind?): TokenKind? {
    if (tokens.kind != TokenKind.LPAREN)
        return inheritedOp
    tokens.advance()
    var lastOp = inheritedOp
    var entryCount = 0
    while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RPAREN) {
        val op = scoreLogicalChain(
            nesting = nesting,
            inheritedOp = if (entryCount == 0)
                lastOp
            else
                null,
            allowComma = false
        )
        if (entryCount == 0)
            lastOp = op
        entryCount++
        if (tokens.kind == TokenKind.COMMA || tokens.kind != TokenKind.RPAREN)
            tokens.advance()
    }
    if (tokens.kind == TokenKind.RPAREN)
        tokens.advance()
    return if (entryCount == 1)
        lastOp
    else
        null
}

/**
 * Scores a balanced `[...]` indexing or collection literal group.
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreBracketGroup(nesting: Int) {
    if (tokens.kind != TokenKind.LBRACKET)
        return
    val prevCollecting = collectingConditionOps
    collectingConditionOps = false
    try {
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACKET) {
            scoreExpression(nesting, allowComma = false)
            if (tokens.kind == TokenKind.COMMA || tokens.kind != TokenKind.RBRACKET)
                tokens.advance()
        }
        if (tokens.kind == TokenKind.RBRACKET)
            tokens.advance()
    } finally {
        collectingConditionOps = prevCollecting
    }
}

/**
 * Scores statements inside a `${...}` string template interpolation block.
 *
 * @param nesting Current enclosing nesting depth.
 */
internal fun BodyComplexityScorer.scoreTemplateExpression(nesting: Int) {
    val prevCollecting = collectingConditionOps
    collectingConditionOps = false
    try {
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
            val before = tokens.tokenIndex
            scoreStatement(nesting)
            if (tokens.kind == TokenKind.SEMICOLON)
                tokens.advance()
            if (tokens.tokenIndex == before)
                tokens.advance()
        }
        if (tokens.kind == TokenKind.RBRACE)
            tokens.advance()
    } finally {
        collectingConditionOps = prevCollecting
    }
}

/**
 * Skips generic `<...>` type arguments inside a local property declaration.
 */
internal fun BodyComplexityScorer.skipTypeArgs() {
    if (tokens.kind != TokenKind.LT)
        return
    tokens.advance()
    var depth = 1
    while (tokens.kind != TokenKind.EOF && depth > 0) {
        when (tokens.kind) {
            TokenKind.LT -> depth++
            TokenKind.GT -> depth--
            TokenKind.LBRACE, TokenKind.SEMICOLON -> return
            else -> {}
        }
        tokens.advance()
    }
}
