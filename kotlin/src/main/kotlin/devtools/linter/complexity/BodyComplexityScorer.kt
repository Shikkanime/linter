package devtools.linter.complexity

import devtools.linter.Increment
import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer
import devtools.linter.style.LambdaMethodReferenceTracker
import devtools.linter.style.StyleOptions
import devtools.linter.unused.FunctionUsageTracker

internal class BodyComplexityScorer(
    internal val tokens: KotlinTokenStream,
    internal var functionName: String?,
    internal val functionTracker: FunctionUsageTracker? = null,
    internal val identScratch: CharArray = CharArray(128),
    internal val collector: LintViolationCollector? = null,
    internal val styleOptions: StyleOptions = StyleOptions(enabled = false),
    private val forbidLocalPropertyKDoc: Boolean = false,
    internal val forbidDirectMockK: Boolean = false,
    internal val suppressed: Boolean = false,
    internal val methodRefTracker: LambdaMethodReferenceTracker? = null
) {
    internal data class BraceCandidate(
        val line: Int,
        val keyword: String
    )

    internal class IfChainState {
        var justifiesBraces: Boolean = false
        var firstLine: Int = -1
        var firstKeyword: String = ""
        var extraCandidates: ArrayList<BraceCandidate>? = null

        /**
         * Records a removable single-line brace branch inside this `if`/`else` chain.
         *
         * @param line Opening line number of `{`.
         * @param keyword Control-flow keyword (`if` or `else`).
         */
        fun addCandidate(line: Int, keyword: String) {
            if (firstLine < 0) {
                firstLine = line
                firstKeyword = keyword
                return
            }
            val target = extraCandidates
                ?: ArrayList<BraceCandidate>(2)
                    .also { extraCandidates = it }
            target.add(BraceCandidate(line, keyword))
        }

        /**
         * Emits `if-else-braces` violations when no branch in the chain required braces.
         *
         * @param collector Optional violation sink for the current file.
         */
        fun emitViolations(collector: LintViolationCollector?) {
            if (justifiesBraces || firstLine < 0 || collector == null)
                return
            collector.addStyle(
                "if-else-braces",
                firstLine,
                "Omit unnecessary braces on single-line '$firstKeyword' branch."
            )
            val extras = extraCandidates ?: return
            for ((line, keyword) in extras) {
                collector.addStyle(
                    "if-else-braces",
                    line,
                    "Omit unnecessary braces on single-line '$keyword' branch."
                )
            }
        }
    }

    internal data class OperandState(
        var lastOp: TokenKind?,
        var prevKind: TokenKind? = null,
        var prevWasThis: Boolean = false,
        var consumedAny: Boolean = false,
        var lastCalleeWasZeroArg: Boolean = false,
        var chainHasCall: Boolean = false,
        var chainHasBareReceiver: Boolean = false,
        var pendingDotLine: Int = -1,
        var pendingDotNewline: Boolean = false,
        var pendingGenericCall: Boolean = false,
        var pendingGenericCallBrokeLine: Boolean = false,
        var pendingGenericCallDotLine: Int = -1,
        var pendingGenericIsFilter: Boolean = false,
        var pendingGenericCallLine: Int = -1,
        var lastCallWasFilter: Boolean = false,
        var pendingTrailingFilter: Boolean = false,
        var typeArgDepth: Int = 0
    ) {
        /**
         * Clears chained-call tracking fields when starting a non-qualified or operator boundary.
         */
        fun resetChain() {
            chainHasCall = false
            chainHasBareReceiver = false
            pendingDotLine = -1
            pendingDotNewline = false
            pendingGenericCall = false
            pendingGenericCallBrokeLine = false
            pendingGenericCallDotLine = -1
            pendingGenericIsFilter = false
            pendingGenericCallLine = -1
            lastCallWasFilter = false
            pendingTrailingFilter = false
            typeArgDepth = 0
            lastCalleeWasZeroArg = false
        }
    }

    internal val controlFlow = BodyControlFlowScorer(this)
    internal val constructs = BodyConstructScorer(this)
    internal val operands = BodyOperandScorer(this)
    internal val identifiers = BodyIdentifierScorer(this)

    private var collected: ArrayList<Increment>? = null
    internal var collectingConditionOps: Boolean = false
    internal var conditionOpCount: Int = 0
    internal var lastChainedCallViolationLine: Int = -1
    internal var lastCompletedIfLine: Int = -1
    internal var lastCompletedIfOperands: Int = 0
    internal var lastCompletedIfReturnKey: String? = null

    val increments: List<Increment>
        get() =
            collected ?: emptyList()

    /**
     * Scores a `{ ... }` block at [nesting] depth starting under [baseIndent].
     *
     * @param nesting Current enclosing nesting level.
     * @param baseIndent Leading space indent of the block opening header.
     */
    fun scoreBlock(nesting: Int, baseIndent: Int = tokens.lineIndent) {
        if (tokens.kind != TokenKind.LBRACE)
            return
        scoreDelimitedBlock(
            nesting = nesting,
            openLine = tokens.line,
            baseIndent = baseIndent,
            lambdaTracker = null,
            isLambda = false
        )
    }

    /**
     * Shared loop scoring statements inside a `{ ... }` block or lambda while checking indentation
     * and consecutive mergeable `if (...) return` guards.
     *
     * @param nesting Current enclosing nesting level.
     * @param openLine One-based line number where `{` opened.
     * @param baseIndent Expected base indent for alignment checks.
     * @param lambdaTracker Optional active lambda tracker to notify on `}`.
     * @param isLambda True when inside a lambda block rather than a statement block.
     */
    internal fun scoreDelimitedBlock(
        nesting: Int,
        openLine: Int,
        baseIndent: Int,
        lambdaTracker: LambdaMethodReferenceTracker?,
        isLambda: Boolean
    ) {
        val prevCollecting = collectingConditionOps
        collectingConditionOps = false
        var reportedInnerIndent = false
        var prevGuardKey: String? = null
        var prevGuardOps = 0
        try {
            tokens.advance()
            while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
                if (tokens.kind == TokenKind.SEMICOLON) {
                    tokens.advance()
                    continue
                }
                if (operands.isIndentationActive())
                    reportedInnerIndent = collector?.checkBlockChildIndent(
                        tokens = tokens,
                        openLine = openLine,
                        baseIndent = baseIndent,
                        alreadyReported = reportedInnerIndent
                    ) ?: reportedInnerIndent
                val isPlainIf = tokens.kind == TokenKind.KW_IF
                lastCompletedIfReturnKey = null
                stepBlockStatement(nesting)
                val updatedOps = updateConsecutiveGuardState(isPlainIf, prevGuardKey, prevGuardOps)
                if (updatedOps < 0) {
                    prevGuardKey = null
                    prevGuardOps = 0
                } else if (updatedOps == 0) {
                    prevGuardKey = lastCompletedIfReturnKey
                    prevGuardOps = lastCompletedIfOperands
                } else {
                    prevGuardOps = updatedOps
                }
            }
            if (isLambda)
                lambdaTracker?.exitLambda(tokens, collector)
            if (operands.isIndentationActive())
                collector?.checkClosingBraceIndent(tokens, openLine, baseIndent)
            if (tokens.kind == TokenKind.RBRACE)
                tokens.advance()
        } finally {
            collectingConditionOps = prevCollecting
        }
    }

    /**
     * Evaluates consecutive mergeable `if (...) return` guards after stepping a block statement.
     *
     * @param isPlainIf True when the just-parsed statement began with `if`.
     * @param prevGuardKey Canonical return key of the preceding guard `if`, or null.
     * @param prevGuardOps Cumulative condition operand count of preceding merged guard(s).
     * @return `-1` to reset tracking, `0` to start tracking [lastCompletedIfReturnKey], or positive updated ops.
     */
    internal fun updateConsecutiveGuardState(
        isPlainIf: Boolean,
        prevGuardKey: String?,
        prevGuardOps: Int
    ): Int {
        val currentKey = lastCompletedIfReturnKey
        if (!isPlainIf || currentKey == null)
            return -1
        val currentOps = lastCompletedIfOperands
        if (currentKey == prevGuardKey && isMergeableGuardAllowed(prevGuardOps, currentOps)) {
            collector?.addStyle(
                "mergeable-if-return",
                lastCompletedIfLine,
                "Consecutive 'if' statements with identical return can be merged " +
                    "into a single condition."
            )
            return prevGuardOps + currentOps
        }
        return 0
    }

    /**
     * Returns whether merging two consecutive guard conditions stays within [StyleOptions.maxConditionOperands].
     *
     * @param prevOps Operand count accumulated in preceding guard(s).
     * @param currentOps Operand count in the current guard condition.
     * @return True when `mergeable-if-return` should be emitted.
     */
    private fun isMergeableGuardAllowed(prevOps: Int, currentOps: Int): Boolean {
        if (!styleOptions.enabled || !styleOptions.mergeableIfReturn || suppressed)
            return false
        val maxOps = styleOptions.maxConditionOperands
        return maxOps <= 0 || prevOps + currentOps <= maxOps
    }

    /**
     * Skips a single property initializer expression without recording complexity increments.
     *
     * @param stopAtAccessor When true, stops before a newline-starting `get` / `set` accessor.
     */
    fun skipSingleExpression(stopAtAccessor: Boolean) {
        scoreExpression(nesting = 0, allowComma = false, stopAtAccessor = stopAtAccessor)
        collected?.clear()
    }

    /**
     * Scores a single expression (including logical chains, calls, lambdas, and control flow).
     *
     * @param nesting Current nesting depth.
     * @param allowComma Whether commas are consumed as part of the expression.
     * @param stopAtAccessor Whether to stop at a newline-starting `get`/`set` accessor.
     */
    fun scoreExpression(
        nesting: Int,
        allowComma: Boolean,
        stopAtAccessor: Boolean = false
    ) {
        constructs.scoreLogicalChain(
            nesting = nesting,
            inheritedOp = null,
            allowComma = allowComma,
            stopAtAccessor = stopAtAccessor
        )
    }

    /**
     * Steps one statement or semicolon inside an open `{ ... }` block at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     */
    private fun stepBlockStatement(nesting: Int) {
        val before = tokens.tokenIndex
        if (tokens.kind == TokenKind.SEMICOLON)
            tokens.advance()
        else
            scoreStatement(nesting)
        if (tokens.tokenIndex == before)
            tokens.advance()
    }

    /**
     * Scores one Kotlin statement inside a block at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     */
    internal fun scoreStatement(nesting: Int) {
        when (tokens.kind) {
            TokenKind.KW_IF -> controlFlow.scoreIf(nesting, isElseIf = false)
            TokenKind.KW_WHEN -> constructs.scoreWhen(nesting)
            TokenKind.KW_FOR -> constructs.scoreLoopWithHeader(nesting, "for")
            TokenKind.KW_WHILE -> constructs.scoreLoopWithHeader(nesting, "while")
            TokenKind.KW_DO -> constructs.scoreDoWhile(nesting)
            TokenKind.KW_TRY -> constructs.scoreTry(nesting)
            TokenKind.KW_FUN -> constructs.scoreNestedFunction(nesting)
            TokenKind.KW_VAL, TokenKind.KW_VAR -> scoreLocalProperty(nesting)
            TokenKind.KW_CLASS, TokenKind.KW_INTERFACE -> scoreLocalClass(nesting)
            else -> scoreExpression(nesting, allowComma = false)
        }
    }

    /**
     * Parses a local `val`/`var` declaration at [nesting], validating forbidden property KDoc.
     *
     * @param nesting Current enclosing nesting depth.
     */
    internal fun scoreLocalProperty(nesting: Int) {
        checkLocalPropertyKDoc()
        tokens.advance()
        while (tokens.kind != TokenKind.EOF) {
            if (stepLocalPropertyToken(nesting))
                return
        }
    }

    /**
     * Emits a forbidden-KDoc violation when a KDoc block is attached to the current local variable.
     */
    private fun checkLocalPropertyKDoc() {
        if (!forbidLocalPropertyKDoc || suppressed)
            return
        val target = collector ?: return
        if (tokens.kdocBuffer?.isAttachedTo(tokens.tokenIndex) == true) {
            target.addKDoc(
                KDocViolation(
                    target.displayPath,
                    "<local>",
                    tokens.line,
                    KDocBuffer.FORBIDDEN_PROPERTY_KDOC
                )
            )
        }
    }

    /**
     * Advances through one token of a local property declaration until its initializer or end.
     *
     * @param nesting Current enclosing nesting depth.
     * @return True when the local property declaration has finished.
     */
    private fun stepLocalPropertyToken(nesting: Int): Boolean {
        when (tokens.kind) {
            TokenKind.EQ, TokenKind.KW_BY -> {
                tokens.advance()
                scoreExpression(nesting, allowComma = false)
                return true
            }
            TokenKind.SEMICOLON, TokenKind.RBRACE -> return true
            TokenKind.LPAREN -> constructs.scoreParenGroup(nesting, inheritedOp = null)
            TokenKind.LT -> constructs.skipTypeArgs()
            else -> {
                if (tokens.hadNewlineBefore && isStatementStart(tokens.kind))
                    return true
                tokens.advance()
            }
        }
        return false
    }

    /**
     * Scores a local class or interface body inside a function at [nesting].
     *
     * @param nesting Current enclosing nesting depth.
     */
    internal fun scoreLocalClass(nesting: Int) {
        val headerIndent = tokens.lineIndent
        val savedName = functionName
        functionName = null
        try {
            while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.LBRACE) {
                if (tokens.kind == TokenKind.RBRACE || tokens.kind == TokenKind.SEMICOLON)
                    return
                tokens.advance()
            }
            if (tokens.kind == TokenKind.LBRACE)
                scoreBlock(nesting + 1, minOf(headerIndent, tokens.lineIndent))
        } finally {
            functionName = savedName
        }
    }

    /**
     * Returns whether [kind] starts a new statement after a newline in a local property.
     *
     * @param kind Current [TokenKind].
     * @return True when [kind] introduces a new statement.
     */
    internal fun isStatementStart(kind: TokenKind): Boolean =
        when (kind) {
            TokenKind.KW_IF,
            TokenKind.KW_WHEN,
            TokenKind.KW_FOR,
            TokenKind.KW_WHILE,
            TokenKind.KW_DO,
            TokenKind.KW_TRY,
            TokenKind.KW_VAL,
            TokenKind.KW_VAR,
            TokenKind.KW_FUN,
            TokenKind.KW_RETURN,
            TokenKind.KW_THROW -> true
            else -> false
        }

    /**
     * Appends a Sonar cognitive complexity increment at [line] with base `1` plus [nesting].
     *
     * @param line One-based line number of the construct.
     * @param reason Human-readable construct label.
     * @param nesting Nesting penalty (`0` when construct adds no nesting increment).
     */
    internal fun addIncrement(line: Int, reason: String, nesting: Int) {
        val target = collected
            ?: ArrayList<Increment>(4)
                .also { collected = it }
        target.add(Increment(line = line, reason = reason, base = 1, nesting = nesting))
    }
}
