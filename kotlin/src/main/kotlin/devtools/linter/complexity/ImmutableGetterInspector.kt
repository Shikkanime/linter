package devtools.linter.complexity

private val PURE_GETTER_MEMBERS: Array<String> = arrayOf(
    "toInt",
    "toLong",
    "toDouble",
    "toFloat",
    "toShort",
    "toByte",
    "toUInt",
    "toULong",
    "toString",
    "length",
    "isEmpty",
    "isNotEmpty",
    "isBlank",
    "isNotBlank",
    "abs",
    "coerceAtLeast",
    "coerceAtMost",
    "coerceIn"
)

internal class ImmutableGetterInspector : TokenObserver {
    private var container: ContainerValState? = null
    private var valid: Boolean = true
    private var sawValRef: Boolean = false
    private var hasPending: Boolean = false
    private var pendingKind: TokenKind = TokenKind.EOF
    private var pendingIsBacktick: Boolean = false
    private var pendingInVals: Boolean = false
    private var pendingIsLiteralIdent: Boolean = false
    private var pendingInAllowlist: Boolean = false
    private var prevCommittedKind: TokenKind? = null
    private var prevCommittedWasThis: Boolean = false

    /**
     * Prepares this reusable inspector before scanning a candidate `get() = expr` body.
     *
     * @param target Enclosing container state holding known immutable property names.
     * @param tokens Token stream positioned on the first token of the getter expression.
     */
    fun reset(target: ContainerValState, tokens: KotlinTokenStream) {
        container = target
        valid = true
        sawValRef = false
        hasPending = false
        pendingKind = TokenKind.EOF
        pendingIsBacktick = false
        pendingInVals = false
        pendingIsLiteralIdent = false
        pendingInAllowlist = false
        prevCommittedKind = null
        prevCommittedWasThis = false
        onToken(tokens)
    }

    override fun onToken(tokens: KotlinTokenStream) {
        if (hasPending)
            commitPending(tokens.kind)
        bufferToken(tokens)
    }

    /**
     * Finalizes inspection after expression scanning stops on the lookahead terminator token.
     *
     * @param tokens Token stream positioned on the lookahead token (or [TokenKind.EOF]).
     * @return True when the expression is pure and references only immutable container `val`s.
     */
    fun finish(tokens: KotlinTokenStream): Boolean {
        if (hasPending && tokens.kind == TokenKind.EOF)
            commitPending(TokenKind.EOF)
        container = null
        return valid && sawValRef
    }

    /**
     * Captures preclassified metadata for the current token inside the 1-token lookahead slot.
     *
     * @param tokens Token stream positioned on the token to buffer.
     */
    private fun bufferToken(tokens: KotlinTokenStream) {
        hasPending = true
        pendingKind = tokens.kind
        if (pendingKind != TokenKind.IDENTIFIER) {
            pendingIsBacktick = false
            pendingInVals = false
            pendingIsLiteralIdent = false
            pendingInAllowlist = false
            return
        }
        pendingIsBacktick = tokens.isBacktickIdentifier
        pendingInVals = !pendingIsBacktick && matchesAnyVal(tokens)
        pendingIsLiteralIdent = !pendingIsBacktick &&
            (tokens.textEquals("null") || tokens.textEquals("true") || tokens.textEquals("false"))
        pendingInAllowlist = !pendingIsBacktick && matchesAllowlist(tokens)
    }

    /**
     * Checks whether the current identifier matches a declared immutable `val` in [container].
     *
     * @param tokens Token stream positioned on an identifier token.
     * @return True when [tokens] names one of [ContainerValState.immutableValNames].
     */
    private fun matchesAnyVal(tokens: KotlinTokenStream): Boolean {
        val vals = container?.immutableValNames ?: return false
        for (name in vals) {
            if (tokens.textEquals(name))
                return true
        }
        return false
    }

    /**
     * Checks whether the current member identifier belongs to the pure-getter allowlist.
     *
     * @param tokens Token stream positioned on a member identifier token.
     * @return True when the member call/property is guaranteed pure on immutable values.
     */
    private fun matchesAllowlist(tokens: KotlinTokenStream): Boolean {
        for (allowed in PURE_GETTER_MEMBERS) {
            if (tokens.textEquals(allowed))
                return true
        }
        return false
    }

    /**
     * Validates the previously buffered token using [nextKind] as its immediate follower.
     *
     * @param nextKind Token kind immediately following the buffered token.
     */
    private fun commitPending(nextKind: TokenKind) {
        if (!valid)
            return
        when {
            pendingKind == TokenKind.IDENTIFIER -> validateIdentifierCommit(nextKind)
            !isAllowedGetterToken(pendingKind) -> valid = false
        }
        prevCommittedWasThis = pendingKind == TokenKind.KW_THIS ||
            ((pendingKind == TokenKind.DOT || pendingKind == TokenKind.SAFE_DOT) && prevCommittedWasThis)
        prevCommittedKind = pendingKind
    }

    /**
     * Verifies that a buffered identifier is either an immutable `val`, a boolean/null literal,
     * or a pure member selection.
     *
     * @param nextKind Token kind immediately following the buffered identifier.
     */
    private fun validateIdentifierCommit(nextKind: TokenKind) {
        val isQualified = prevCommittedKind == TokenKind.DOT || prevCommittedKind == TokenKind.SAFE_DOT
        if (isQualified && !prevCommittedWasThis) {
            if (!pendingInAllowlist)
                valid = false
            return
        }
        if (nextKind == TokenKind.LPAREN || pendingIsBacktick) {
            valid = false
            return
        }
        if (pendingInVals) {
            sawValRef = true
            return
        }
        if (!pendingIsLiteralIdent)
            valid = false
    }

    /**
     * Returns whether a non-identifier [kind] is permitted inside a pure immutable `val` getter.
     *
     * @param kind Buffered [TokenKind] to check.
     * @return True for literal, operator, delimiter, `if`/`else`, or `this` tokens.
     */
    private fun isAllowedGetterToken(kind: TokenKind): Boolean =
        when (kind) {
            TokenKind.LITERAL,
            TokenKind.OPERATOR,
            TokenKind.LPAREN,
            TokenKind.RPAREN,
            TokenKind.LBRACKET,
            TokenKind.RBRACKET,
            TokenKind.COMMA,
            TokenKind.DOT,
            TokenKind.SAFE_DOT,
            TokenKind.ANDAND,
            TokenKind.OROR,
            TokenKind.LT,
            TokenKind.GT,
            TokenKind.BANG,
            TokenKind.DOUBLE_BANG,
            TokenKind.KW_IF,
            TokenKind.KW_ELSE,
            TokenKind.KW_THIS -> true
            else -> false
        }
}
