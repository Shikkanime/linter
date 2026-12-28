package devtools.linter.complexity

internal class BodyConstructScorer(private val scorer: BodyComplexityScorer) {
    /**
     * Scores a `when` expression/statement and all its entries at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     */
    fun scoreWhen(nesting: Int) {
        val headerIndent = scorer.tokens.lineIndent
        scorer.addIncrement(scorer.tokens.line, "when", nesting = nesting)
        val prevCollecting = scorer.collectingConditionOps
        scorer.collectingConditionOps = false
        try {
            scorer.tokens.advance()
            if (scorer.tokens.kind == TokenKind.LPAREN)
                scoreParenGroup(nesting, inheritedOp = null)
            if (scorer.tokens.kind != TokenKind.LBRACE)
                return

            val openLine = scorer.tokens.line
            val baseIndent = minOf(headerIndent, scorer.tokens.lineIndent)
            var reportedInnerIndent = false
            scorer.tokens.advance()
            while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RBRACE) {
                if (scorer.operands.isIndentationActive())
                    reportedInnerIndent = scorer.collector?.checkBlockChildIndent(
                        tokens = scorer.tokens,
                        openLine = openLine,
                        baseIndent = baseIndent,
                        alreadyReported = reportedInnerIndent
                    ) ?: reportedInnerIndent
                stepWhenBody(nesting + 1)
            }
            if (scorer.operands.isIndentationActive())
                scorer.collector?.checkClosingBraceIndent(scorer.tokens, openLine, baseIndent)
            if (scorer.tokens.kind == TokenKind.RBRACE)
                scorer.tokens.advance()
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
    }

    /**
     * Processes one entry inside a `when` body and guarantees token progress.
     *
     * @param entryNesting Nesting depth inside `when` branches.
     */
    private fun stepWhenBody(entryNesting: Int) {
        val before = scorer.tokens.tokenIndex
        scoreWhenEntry(entryNesting)
        if (scorer.tokens.tokenIndex == before)
            scorer.tokens.advance()
    }

    /**
     * Scores a single `when` branch header and arrow target at [entryNesting].
     *
     * @param entryNesting Nesting depth inside the `when` branch.
     */
    private fun scoreWhenEntry(entryNesting: Int) {
        while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RBRACE) {
            val before = scorer.tokens.tokenIndex
            if (stepWhenEntry(entryNesting))
                return
            if (scorer.tokens.tokenIndex == before)
                scorer.tokens.advance()
        }
    }

    /**
     * Advances one condition/guard/arrow step of a `when` entry.
     *
     * @param entryNesting Nesting depth inside the `when` branch.
     * @return True once the `->` branch has finished.
     */
    private fun stepWhenEntry(entryNesting: Int): Boolean {
        if (scorer.tokens.kind == TokenKind.ARROW) {
            scorer.tokens.advance()
            scorer.controlFlow.scoreBranch(entryNesting)
            if (scorer.tokens.kind == TokenKind.SEMICOLON)
                scorer.tokens.advance()
            return true
        }
        if (scorer.tokens.kind == TokenKind.KW_ELSE) {
            scorer.tokens.advance()
            return false
        }
        if (scorer.tokens.kind == TokenKind.KW_IF) {
            scorer.tokens.advance()
            scoreLogicalChain(entryNesting, inheritedOp = null, allowComma = false)
            return false
        }
        scoreLogicalChain(entryNesting, inheritedOp = null, allowComma = true)
        if (scorer.tokens.kind == TokenKind.COMMA) {
            scorer.tokens.advance()
            return false
        }
        return scorer.tokens.kind != TokenKind.ARROW && scorer.tokens.kind != TokenKind.KW_IF
    }

    /**
     * Scores a `for` or `while` loop header and body at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     * @param reason Complexity increment label (`for` or `while`).
     */
    fun scoreLoopWithHeader(nesting: Int, reason: String) {
        val headerIndent = scorer.tokens.lineIndent
        scorer.addIncrement(scorer.tokens.line, reason, nesting = nesting)
        scorer.tokens.advance()

        if (scorer.tokens.kind == TokenKind.LPAREN) {
            if (reason == "while")
                scoreConditionParenGroup(nesting, scorer.tokens.line)
            else
                scoreParenGroup(nesting, inheritedOp = null)
        }

        scorer.controlFlow.scoreBranch(nesting + 1, minOf(headerIndent, scorer.tokens.lineIndent))
    }

    /**
     * Scores a `do-while` loop body and trailing `while` condition at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     */
    fun scoreDoWhile(nesting: Int) {
        val headerIndent = scorer.tokens.lineIndent
        scorer.addIncrement(scorer.tokens.line, "do-while", nesting = nesting)
        scorer.tokens.advance()

        scorer.controlFlow.scoreBranch(nesting + 1, headerIndent)

        if (scorer.tokens.kind == TokenKind.KW_WHILE) {
            scorer.tokens.advance()
            if (scorer.tokens.kind == TokenKind.LPAREN)
                scoreConditionParenGroup(nesting, scorer.tokens.line)
        }
    }

    /**
     * Scores a parenthesized `if` or `while` condition and checks its boolean operand count.
     *
     * @param nesting Current enclosing nesting depth.
     * @param condLine Line number where the condition opens.
     * @return Total number of boolean operands in this condition.
     */
    fun scoreConditionParenGroup(nesting: Int, condLine: Int): Int {
        val prevCollecting = scorer.collectingConditionOps
        val prevCount = scorer.conditionOpCount
        scorer.collectingConditionOps = true
        scorer.conditionOpCount = 0
        try {
            scoreParenGroup(nesting, inheritedOp = null)
            val maxOps = scorer.styleOptions.maxConditionOperands
            val totalOperands = 1 + scorer.conditionOpCount
            if (isConditionStyleActive(maxOps) && totalOperands > maxOps) {
                scorer.collector?.addStyle(
                    "condition-operands",
                    condLine,
                    "Condition has $totalOperands operands (max $maxOps); " +
                        "extract it into a dedicated function."
                )
            }
            return totalOperands
        } finally {
            scorer.collectingConditionOps = prevCollecting
            scorer.conditionOpCount = prevCount
        }
    }

    /**
     * Returns whether boolean condition operand checks are active for the current scope.
     *
     * @param maxOps Configured maximum operand threshold.
     * @return True when style checks are enabled, [maxOps] is positive, and not suppressed.
     */
    private fun isConditionStyleActive(maxOps: Int): Boolean =
        scorer.styleOptions.enabled && maxOps > 0 && !scorer.suppressed

    /**
     * Scores `try`, `catch`, and `finally` blocks at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     */
    fun scoreTry(nesting: Int) {
        val tryIndent = scorer.tokens.lineIndent
        val prevCollecting = scorer.collectingConditionOps
        scorer.collectingConditionOps = false
        try {
            scorer.tokens.advance()
            if (scorer.tokens.kind == TokenKind.LBRACE)
                scorer.scoreBlock(nesting, tryIndent)

            while (scorer.tokens.kind == TokenKind.KW_CATCH) {
                val catchIndent = scorer.tokens.lineIndent
                scorer.addIncrement(scorer.tokens.line, "catch", nesting = nesting)
                scorer.tokens.advance()
                if (scorer.tokens.kind == TokenKind.LPAREN)
                    scoreParenGroup(nesting, inheritedOp = null)
                if (scorer.tokens.kind == TokenKind.LBRACE)
                    scorer.scoreBlock(nesting + 1, minOf(catchIndent, scorer.tokens.lineIndent))
            }

            if (scorer.tokens.kind == TokenKind.KW_FINALLY) {
                val finallyIndent = scorer.tokens.lineIndent
                scorer.tokens.advance()
                if (scorer.tokens.kind == TokenKind.LBRACE)
                    scorer.scoreBlock(nesting, finallyIndent)
            }
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
    }

    /**
     * Scores a nested local or anonymous function at `nesting + 1`.
     *
     * @param nesting Current enclosing nesting depth.
     */
    fun scoreNestedFunction(nesting: Int) {
        val headerIndent = scorer.tokens.lineIndent
        val savedName = scorer.functionName
        val prevCollecting = scorer.collectingConditionOps
        scorer.functionName = null
        scorer.collectingConditionOps = false
        try {
            scorer.tokens.advance()
            skipNestedFunctionHeader(nesting + 1)
            if (scorer.tokens.kind == TokenKind.LBRACE) {
                scorer.scoreBlock(nesting + 1, minOf(headerIndent, scorer.tokens.lineIndent))
            } else if (scorer.tokens.kind == TokenKind.EQ) {
                scorer.tokens.advance()
                scorer.scoreExpression(nesting + 1, allowComma = false)
            }
        } finally {
            scorer.functionName = savedName
            scorer.collectingConditionOps = prevCollecting
        }
    }

    /**
     * Skips a nested function signature while scoring any default parameter expressions.
     *
     * @param bodyNesting Nesting depth used for default-value expressions.
     */
    private fun skipNestedFunctionHeader(bodyNesting: Int) {
        while (scorer.tokens.kind != TokenKind.EOF) {
            if (scorer.tokens.kind == TokenKind.LBRACE || scorer.tokens.kind == TokenKind.EQ)
                return
            if (scorer.tokens.kind == TokenKind.RBRACE || scorer.tokens.kind == TokenKind.SEMICOLON)
                return
            if (scorer.tokens.kind == TokenKind.LPAREN)
                scoreParenGroup(bodyNesting, inheritedOp = null)
            else
                scorer.tokens.advance()
        }
    }

    /**
     * Scores an anonymous `object` literal expression at `nesting + 1`.
     *
     * @param nesting Current enclosing nesting depth.
     */
    fun scoreObjectLiteral(nesting: Int) {
        val headerIndent = scorer.tokens.lineIndent
        val savedName = scorer.functionName
        val prevCollecting = scorer.collectingConditionOps
        scorer.functionName = null
        scorer.collectingConditionOps = false
        try {
            scorer.tokens.advance()
            while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.LBRACE) {
                when (scorer.tokens.kind) {
                    TokenKind.LPAREN -> scoreParenGroup(nesting + 1, inheritedOp = null)
                    TokenKind.RBRACE, TokenKind.SEMICOLON -> return
                    else -> scorer.tokens.advance()
                }
            }
            if (scorer.tokens.kind == TokenKind.LBRACE)
                scorer.scoreBlock(nesting + 1, minOf(headerIndent, scorer.tokens.lineIndent))
        } finally {
            scorer.functionName = savedName
            scorer.collectingConditionOps = prevCollecting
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
    fun scoreLogicalChain(
        nesting: Int,
        inheritedOp: TokenKind?,
        allowComma: Boolean,
        stopAtAccessor: Boolean = false
    ): TokenKind? {
        val chainStartLine = scorer.tokens.line
        var lastOp = scorer.operands.scoreOperandChain(
            nesting = nesting,
            inheritedOp = inheritedOp,
            allowComma = allowComma,
            stopAtAccessor = stopAtAccessor
        )
        var directOps = 0
        var prevOperandEndLine = scorer.tokens.previousLine
        var hasSameLineOperands = false
        val isConditionRoot = scorer.collectingConditionOps

        while (scorer.tokens.kind == TokenKind.ANDAND || scorer.tokens.kind == TokenKind.OROR) {
            directOps++
            if (isConditionRoot)
                scorer.conditionOpCount++
            lastOp = recordLogicalOperator(lastOp)
            scorer.tokens.advance()
            if (scorer.tokens.line == prevOperandEndLine)
                hasSameLineOperands = true
            val rightLast = scorer.operands.scoreOperandChain(
                nesting = nesting,
                inheritedOp = lastOp,
                allowComma = allowComma,
                stopAtAccessor = stopAtAccessor
            )
            prevOperandEndLine = scorer.tokens.previousLine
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
    private fun recordLogicalOperator(lastOp: TokenKind?): TokenKind {
        val opKind = scorer.tokens.kind
        if (opKind != lastOp) {
            val symbol = if (opKind == TokenKind.ANDAND)
                "&&"
            else
                "||"
            scorer.addIncrement(scorer.tokens.line, symbol, nesting = 0)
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
    private fun checkChainOperandLayout(
        isConditionRoot: Boolean,
        directOps: Int,
        hasSameLineOperands: Boolean,
        chainStartLine: Int
    ) {
        if (isConditionRoot || !hasSameLineOperands)
            return
        val maxOps = scorer.styleOptions.maxConditionOperands
        val totalOperands = 1 + directOps
        if (isConditionStyleActive(maxOps) && totalOperands > maxOps) {
            scorer.collector?.addStyle(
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
    fun scoreLabeledLoopIfPresent(nesting: Int): TokenKind {
        scorer.tokens.advance()
        return when (scorer.tokens.kind) {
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
    fun scoreJump(keyword: String) {
        val jumpLine = scorer.tokens.line
        scorer.tokens.advance()
        if (scorer.tokens.kind == TokenKind.AT && !scorer.tokens.hadSpaceBefore) {
            scorer.tokens.advance()
            if (scorer.tokens.kind == TokenKind.IDENTIFIER && !scorer.tokens.hadSpaceBefore) {
                scorer.addIncrement(jumpLine, "$keyword@${scorer.tokens.text}", nesting = 0)
                scorer.tokens.advance()
            }
        }
    }

    /**
     * Consumes a `return` or labeled `return@label` expression prefix.
     */
    fun scoreReturnOrLabel() {
        scorer.tokens.advance()
        if (scorer.tokens.kind == TokenKind.AT && !scorer.tokens.hadSpaceBefore) {
            scorer.tokens.advance()
            if (scorer.tokens.kind == TokenKind.IDENTIFIER && !scorer.tokens.hadSpaceBefore)
                scorer.tokens.advance()
        }
    }

    /**
     * Scores a balanced `(...)` expression or argument list and returns its single-entry operator.
     *
     * @param nesting Current enclosing nesting depth.
     * @param inheritedOp Logical operator inherited from an enclosing grouping context.
     * @return Logical operator for single-entry groups, or null.
     */
    fun scoreParenGroup(nesting: Int, inheritedOp: TokenKind?): TokenKind? {
        if (scorer.tokens.kind != TokenKind.LPAREN)
            return inheritedOp
        scorer.tokens.advance()
        var lastOp = inheritedOp
        var entryCount = 0
        while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RPAREN) {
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
            if (scorer.tokens.kind == TokenKind.COMMA || scorer.tokens.kind != TokenKind.RPAREN)
                scorer.tokens.advance()
        }
        if (scorer.tokens.kind == TokenKind.RPAREN)
            scorer.tokens.advance()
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
    fun scoreBracketGroup(nesting: Int) {
        if (scorer.tokens.kind != TokenKind.LBRACKET)
            return
        val prevCollecting = scorer.collectingConditionOps
        scorer.collectingConditionOps = false
        try {
            scorer.tokens.advance()
            while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RBRACKET) {
                scorer.scoreExpression(nesting, allowComma = false)
                if (scorer.tokens.kind == TokenKind.COMMA || scorer.tokens.kind != TokenKind.RBRACKET)
                    scorer.tokens.advance()
            }
            if (scorer.tokens.kind == TokenKind.RBRACKET)
                scorer.tokens.advance()
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
    }

    /**
     * Scores statements inside a `${...}` string template interpolation block.
     *
     * @param nesting Current enclosing nesting depth.
     */
    fun scoreTemplateExpression(nesting: Int) {
        val prevCollecting = scorer.collectingConditionOps
        scorer.collectingConditionOps = false
        try {
            scorer.tokens.advance()
            while (scorer.tokens.kind != TokenKind.EOF && scorer.tokens.kind != TokenKind.RBRACE) {
                val before = scorer.tokens.tokenIndex
                scorer.scoreStatement(nesting)
                if (scorer.tokens.kind == TokenKind.SEMICOLON)
                    scorer.tokens.advance()
                if (scorer.tokens.tokenIndex == before)
                    scorer.tokens.advance()
            }
            if (scorer.tokens.kind == TokenKind.RBRACE)
                scorer.tokens.advance()
        } finally {
            scorer.collectingConditionOps = prevCollecting
        }
    }

    /**
     * Skips generic `<...>` type arguments inside a local property declaration.
     */
    fun skipTypeArgs() {
        if (scorer.tokens.kind != TokenKind.LT)
            return
        scorer.tokens.advance()
        var depth = 1
        while (scorer.tokens.kind != TokenKind.EOF && depth > 0) {
            when (scorer.tokens.kind) {
                TokenKind.LT -> depth++
                TokenKind.GT -> depth--
                TokenKind.LBRACE, TokenKind.SEMICOLON -> return
                else -> {}
            }
            scorer.tokens.advance()
        }
    }
}
