package devtools.linter.complexity
import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer

internal class ParserContainerHeader(private val parser: KotlinComplexityParser) {
    /**
     * Parses enum entry declarations up to `;` or `}`, checking forbidden KDoc on each entry.
     *
     * @param scope Enclosing enum class scope.
     * @param openLine One-based opening line number of `{`.
     * @param baseIndent Expected leading indentation of the enum header.
     * @return True if an indentation violation was already emitted inside the enum body.
     */
    fun parseEnumEntries(
        scope: List<String>,
        openLine: Int,
        baseIndent: Int
    ): Boolean {
        var reportedInnerIndent = false
        while (parser.tokens.kind != TokenKind.EOF && parser.tokens.kind != TokenKind.RBRACE) {
            if (parser.tokens.kind == TokenKind.SEMICOLON) {
                parser.tokens.advance()
                return reportedInnerIndent
            }
            if (parser.styleOptions.enabled && parser.styleOptions.indentation)
                reportedInnerIndent = parser.collector.checkBlockChildIndent(
                    tokens = parser.tokens,
                    openLine = openLine,
                    baseIndent = baseIndent,
                    alreadyReported = reportedInnerIndent
                )
            val entryMeta = skipEnumEntryAnnotations()
            if (parser.tokens.kind != TokenKind.IDENTIFIER)
                return reportedInnerIndent
            val entryStartToken = if (entryMeta.first >= 0)
                entryMeta.first
            else
                parser.tokens.tokenIndex
            checkEnumEntryKDoc(scope, entryStartToken, entryMeta.second)
            val entryName = parser.tokens.text
            parser.tokens.advance()
            consumeEnumEntryTail(scope, entryName)
        }
        return reportedInnerIndent
    }

    /**
     * Skips annotations on an enum entry and captures its first token index and suppression status.
     *
     * @return Pair of first annotation token index (or `-1`) and whether `@Suppress` was present.
     */
    private fun skipEnumEntryAnnotations(): Pair<Int, Boolean> {
        var firstToken = -1
        var suppressed = false
        while (parser.tokens.kind == TokenKind.AT) {
            if (firstToken < 0)
                firstToken = parser.tokens.tokenIndex
            if (parser.headerAndAnnotations.skipAnnotationAndCaptureSuppress())
                suppressed = true
        }
        return firstToken to suppressed
    }

    /**
     * Emits a forbidden-KDoc violation when an enum entry carries attached KDoc.
     *
     * @param scope Enclosing enum class scope.
     * @param startToken Token index of the enum entry's first annotation or identifier.
     * @param suppressed True when `@Suppress` applies to the enum entry.
     */
    private fun checkEnumEntryKDoc(
        scope: List<String>,
        startToken: Int,
        suppressed: Boolean
    ) {
        if (!parser.kdocOptions.enabled || !parser.kdocOptions.forbidOnProperties || suppressed)
            return
        if (parser.tokens.kdocBuffer?.isAttachedTo(startToken) == true) {
            parser.collector.addKDoc(
                KDocViolation(
                    parser.displayPath,
                    parser.qualify(scope, parser.tokens.text),
                    parser.tokens.line,
                    KDocBuffer.FORBIDDEN_ENUM_ENTRY_KDOC
                )
            )
        }
    }

    /**
     * Consumes constructor arguments, optional class body, and trailing comma of an enum entry.
     *
     * @param scope Enclosing enum class scope.
     * @param entryName Identifier of the enum entry.
     */
    private fun consumeEnumEntryTail(scope: List<String>, entryName: String) {
        if (parser.tokens.kind == TokenKind.LPAREN)
            parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        if (parser.tokens.kind == TokenKind.LBRACE) {
            val openLine = parser.tokens.line
            val baseIndent = parser.tokens.lineIndent
            parser.tokens.advance()
            parser.parseDeclarationBlock(
                scope = scope + entryName,
                stopAtRBrace = true,
                isEnumBody = false,
                enclosingMockKExtension = false,
                containerName = entryName,
                containerLine = openLine,
                openLine = openLine,
                baseIndent = baseIndent
            )
        }
        if (parser.tokens.kind == TokenKind.COMMA)
            parser.tokens.advance()
    }

    /**
     * Skips type parameters, inspects the primary constructor, and skips supertypes/where clauses.
     *
     * @param classScope Qualified scope of the container being parsed.
     * @param classSuppressed True when the container is `@Suppress`-annotated.
     * @return True when the container header declared a supertype list.
     */
    fun skipContainerHeader(
        classScope: List<String>,
        classSuppressed: Boolean
    ): Boolean {
        if (parser.tokens.kind == TokenKind.LT)
            parser.headerAndAnnotations.skipAngleBrackets()

        skipOptionalPrimaryConstructor(classScope, classSuppressed)

        val hasSuperTypes = parser.tokens.kind == TokenKind.COLON
        if (hasSuperTypes) {
            parser.tokens.advance()
            skipSuperTypeList(classSuppressed)
        }

        if (parser.tokens.kind == TokenKind.KW_WHERE) {
            parser.tokens.advance()
            skipWhereClause()
        }
        return hasSuperTypes
    }

    /**
     * Inspects an optional primary constructor parameter list after any modifiers/annotations.
     *
     * @param classScope Qualified scope of the owning class.
     * @param classSuppressed True when the class is `@Suppress`-annotated.
     */
    private fun skipOptionalPrimaryConstructor(
        classScope: List<String>,
        classSuppressed: Boolean
    ) {
        if (parser.tokens.kind == TokenKind.LPAREN) {
            inspectPrimaryConstructorParams(classScope, classSuppressed)
            return
        }
        if (parser.tokens.hadNewlineBefore)
            return

        while (isConstructorModifierToken()) {
            if (parser.tokens.hadNewlineBefore)
                return
            if (parser.tokens.kind == TokenKind.AT)
                parser.headerAndAnnotations.skipAnnotation()
            else
                parser.tokens.advance()
        }
        if (parser.tokens.kind == TokenKind.KW_CONSTRUCTOR) {
            parser.tokens.advance()
            if (parser.tokens.kind == TokenKind.LPAREN)
                inspectPrimaryConstructorParams(classScope, classSuppressed)
        }
    }

    /**
     * Returns whether the current token can precede `constructor` in a primary constructor header.
     *
     * @return True for `@` annotations or modifier words.
     */
    private fun isConstructorModifierToken(): Boolean =
        parser.tokens.kind == TokenKind.AT ||
            (parser.tokens.kind == TokenKind.IDENTIFIER && parser.headerAndAnnotations.isModifierWord(parser.tokens.text))

    /**
     * Scans primary constructor parameters for forbidden KDoc, DTO `= null` defaults, and calls.
     *
     * @param classScope Qualified scope of the owning class.
     * @param classSuppressed True when the owning class is `@Suppress`-annotated.
     */
    private fun inspectPrimaryConstructorParams(
        classScope: List<String>,
        classSuppressed: Boolean
    ) {
        if (parser.tokens.kind != TokenKind.LPAREN)
            return
        parser.tokens.advance()
        while (parser.tokens.kind != TokenKind.EOF && parser.tokens.kind != TokenKind.RPAREN) {
            val before = parser.tokens.tokenIndex
            parsePrimaryConstructorParam(classScope, classSuppressed)
            if (parser.tokens.kind == TokenKind.COMMA)
                parser.tokens.advance()
            else if (parser.tokens.tokenIndex == before)
                parser.tokens.advance()
        }
        if (parser.tokens.kind == TokenKind.RPAREN)
            parser.tokens.advance()
    }

    /**
     * Parses a single primary constructor parameter, enforcing KDoc and DTO nullable default rules.
     *
     * @param classScope Qualified scope of the owning class.
     * @param classSuppressed True when the owning class is `@Suppress`-annotated.
     */
    private fun parsePrimaryConstructorParam(
        classScope: List<String>,
        classSuppressed: Boolean
    ) {
        var paramStartToken = -1
        var paramSuppressed = classSuppressed
        var isProperty = false
        var isValProperty = false
        var isOverridable = false
        var lastName: String? = null
        var paramLine = parser.tokens.line

        while (isParamHeaderToken()) {
            if (paramStartToken < 0)
                paramStartToken = parser.tokens.tokenIndex
            when (parser.tokens.kind) {
                TokenKind.AT -> {
                    paramSuppressed = paramSuppressed || parser.headerAndAnnotations.skipAnnotationAndCaptureSuppress()
                    lastName = null
                }
                TokenKind.KW_VAL -> {
                    isProperty = true
                    isValProperty = true
                    lastName = null
                    parser.tokens.advance()
                }
                TokenKind.KW_VAR -> {
                    isProperty = true
                    isValProperty = false
                    lastName = null
                    parser.tokens.advance()
                }
                else -> {
                    isOverridable = isOverridable || (!isProperty && isOverridableParamModifier())
                    lastName = parser.tokens.text
                    paramLine = parser.tokens.line
                    parser.tokens.advance()
                }
            }
        }

        recordImmutableConstructorParam(isValProperty, isOverridable, lastName)
        checkConstructorPropertyKDoc(classScope, lastName, paramLine, paramStartToken, isProperty, paramSuppressed)

        var isNullableType = false
        if (parser.tokens.kind == TokenKind.COLON) {
            parser.tokens.advance()
            isNullableType = skipConstructorParamType()
        }
        if (parser.tokens.kind == TokenKind.EQ) {
            parser.tokens.advance()
            checkDtoConstructorNullableDefault(lastName, isProperty, isNullableType, paramSuppressed)
            skipConstructorParamDefault()
        }
    }

    /**
     * Registers a non-overridable primary constructor `val` parameter in the current container.
     *
     * @param isValProperty True when the parameter is a `val` property.
     * @param isOverridable True when marked `open`, `abstract`, or `override`.
     * @param paramName Parameter identifier, or null when absent.
     */
    private fun recordImmutableConstructorParam(
        isValProperty: Boolean,
        isOverridable: Boolean,
        paramName: String?
    ) {
        if (!isValProperty || isOverridable || paramName == null)
            return
        if (parser.containerStack.isNotEmpty())
            parser.containerStack[parser.containerStack.lastIndex].immutableValNames.add(paramName)
    }

    /**
     * Returns whether the current token belongs to the header/modifiers/name of a parameter.
     *
     * @return True for `@`, `val`, `var`, or identifiers.
     */
    private fun isParamHeaderToken(): Boolean =
        parser.tokens.kind == TokenKind.AT ||
            parser.tokens.kind == TokenKind.KW_VAL ||
            parser.tokens.kind == TokenKind.KW_VAR ||
            parser.tokens.kind == TokenKind.IDENTIFIER

    /**
     * Returns whether the current identifier modifier marks a constructor property overridable.
     *
     * @return True for `override`, `open`, or `abstract`.
     */
    private fun isOverridableParamModifier(): Boolean =
        parser.tokens.textEquals("override") ||
            parser.tokens.textEquals("open") ||
            parser.tokens.textEquals("abstract")

    /**
     * Emits a forbidden-KDoc violation when a primary constructor `val`/`var` property has KDoc.
     *
     * @param classScope Qualified scope of the owning class.
     * @param paramName Parameter identifier, or null if absent.
     * @param paramLine One-based line number of the parameter name.
     * @param paramStartToken Starting token index of the parameter declaration.
     * @param isProperty True when declared with `val` or `var`.
     * @param paramSuppressed True when `@Suppress` applies to the parameter or class.
     */
    private fun checkConstructorPropertyKDoc(
        classScope: List<String>,
        paramName: String?,
        paramLine: Int,
        paramStartToken: Int,
        isProperty: Boolean,
        paramSuppressed: Boolean
    ) {
        if (!isProperty || paramName == null || paramSuppressed)
            return
        if (!parser.kdocOptions.enabled || !parser.kdocOptions.forbidOnProperties)
            return
        if (parser.tokens.kdocBuffer?.isAttachedTo(paramStartToken) == true) {
            parser.collector.addKDoc(
                KDocViolation(
                    parser.displayPath,
                    parser.qualify(classScope, paramName),
                    paramLine,
                    KDocBuffer.FORBIDDEN_CONSTRUCTOR_PROPERTY_KDOC
                )
            )
        }
    }

    /**
     * Skips a primary constructor parameter type annotation and reports whether it is nullable.
     *
     * @return True when the top-level type ends with `?`.
     */
    private fun skipConstructorParamType(): Boolean {
        var lastWasQuestion = false
        while (parser.tokens.kind != TokenKind.EOF) {
            when (parser.tokens.kind) {
                TokenKind.EQ, TokenKind.COMMA, TokenKind.RPAREN -> return lastWasQuestion
                TokenKind.LPAREN -> {
                    parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                    lastWasQuestion = false
                }
                TokenKind.LT -> {
                    parser.headerAndAnnotations.skipAngleBrackets()
                    lastWasQuestion = false
                }
                TokenKind.LBRACKET -> {
                    parser.headerAndAnnotations.skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
                    lastWasQuestion = false
                }
                TokenKind.AT -> parser.headerAndAnnotations.skipAnnotation()
                TokenKind.QUESTION -> {
                    parser.tokens.advance()
                    lastWasQuestion = true
                }
                else -> {
                    parser.tokens.advance()
                    lastWasQuestion = false
                }
            }
        }
        return lastWasQuestion
    }

    /**
     * Reports a `dto-nullable-default` violation when a nullable DTO property defaults to `= null`.
     *
     * @param paramName Declared parameter name.
     * @param isProperty True when declared with `val` or `var`.
     * @param isNullableType True when the parameter type is nullable at top level.
     * @param paramSuppressed True when `@Suppress` applies.
     */
    private fun checkDtoConstructorNullableDefault(
        paramName: String?,
        isProperty: Boolean,
        isNullableType: Boolean,
        paramSuppressed: Boolean
    ) {
        if (parser.tokens.kind != TokenKind.IDENTIFIER || !parser.tokens.textEquals("null"))
            return
        val nullLine = parser.tokens.line
        parser.tokens.advance()
        val isSimpleNull = parser.tokens.kind == TokenKind.COMMA || parser.tokens.kind == TokenKind.RPAREN
        if (!isSimpleNull || !isProperty || !isNullableType)
            return
        if (parser.propertyHandler.isDtoNullableDefaultRuleActive(paramSuppressed)) {
            parser.collector.addConvention(
                "dto-nullable-default",
                nullLine,
                "Nullable DTO property '${paramName ?: "<property>"}' must not declare '= null' default."
            )
        }
    }

    /**
     * Skips remaining tokens of a primary constructor default expression while tracking calls.
     */
    private fun skipConstructorParamDefault() {
        var prevKind: TokenKind? = null
        while (parser.tokens.kind != TokenKind.EOF) {
            val current = parser.tokens.kind
            if (current == TokenKind.COMMA || current == TokenKind.RPAREN)
                return
            prevKind = stepDefaultToken(current, prevKind)
        }
    }

    /**
     * Consumes one token or balanced group inside a primary constructor default expression.
     *
     * @param current Current [TokenKind].
     * @param prevKind Immediately preceding [TokenKind].
     * @return Normalized trailing [TokenKind] for callable-site detection.
     */
    private fun stepDefaultToken(current: TokenKind, prevKind: TokenKind?): TokenKind {
        when (current) {
            TokenKind.LPAREN -> {
                parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                return TokenKind.RPAREN
            }
            TokenKind.LBRACE -> {
                parser.headerAndAnnotations.skipBalanced(TokenKind.LBRACE, TokenKind.RBRACE)
                return TokenKind.RBRACE
            }
            TokenKind.LBRACKET -> {
                parser.headerAndAnnotations.skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
                return TokenKind.RBRACKET
            }
            TokenKind.IDENTIFIER -> {
                if (parser.functionTracker != null)
                    parser.headerAndAnnotations.recordBalancedIdentifierIfCallable(prevKind)
                else
                    parser.tokens.advance()
                return TokenKind.IDENTIFIER
            }
            else -> {
                parser.tokens.advance()
                return current
            }
        }
    }

    /**
     * Skips a container's `: SuperType(...)` list and analyzes any `by` delegation expression.
     *
     * @param suppressed True when the container is `@Suppress`-annotated.
     */
    private fun skipSuperTypeList(suppressed: Boolean) {
        var expectType = true
        while (parser.tokens.kind != TokenKind.EOF) {
            if (isSuperTypeTerminator(expectType))
                return
            val nextExpect = stepSuperTypeToken(expectType, suppressed) ?: return
            expectType = nextExpect
        }
    }

    /**
     * Returns whether the supertype list has ended before the current token.
     *
     * @param expectType True when another type name or separator is expected.
     * @return True when the supertype list terminates here.
     */
    private fun isSuperTypeTerminator(expectType: Boolean): Boolean {
        val kind = parser.tokens.kind
        if (kind == TokenKind.LBRACE || kind == TokenKind.KW_WHERE)
            return true
        if (kind == TokenKind.RBRACE || kind == TokenKind.SEMICOLON)
            return true
        return parser.tokens.hadNewlineBefore && !expectType && kind != TokenKind.COMMA
    }

    /**
     * Advances one token or type argument group inside a supertype list.
     *
     * @param expectType True when a type name is expected next.
     * @param suppressed True when the container is `@Suppress`-annotated.
     * @return Updated `expectType` state, or null if the supertype list ended.
     */
    private fun stepSuperTypeToken(expectType: Boolean, suppressed: Boolean): Boolean? =
        when (parser.tokens.kind) {
            TokenKind.COMMA, TokenKind.DOT -> {
                parser.tokens.advance()
                true
            }
            TokenKind.KW_BY -> {
                parser.tokens.advance()
                parser.createScorer(functionName = null, suppressed = suppressed)
                    .skipSingleExpression(stopAtAccessor = false)
                false
            }
            TokenKind.LPAREN -> {
                parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                false
            }
            TokenKind.LT -> {
                parser.headerAndAnnotations.skipAngleBrackets()
                false
            }
            TokenKind.IDENTIFIER -> stepSuperTypeIdentifier(expectType)
            else -> null
        }

    /**
     * Consumes a supertype identifier when expected, or terminates the supertype list.
     *
     * @param expectType True when an identifier is valid at this position.
     * @return `false` if consumed, or null if unexpected.
     */
    private fun stepSuperTypeIdentifier(expectType: Boolean): Boolean? {
        if (!expectType)
            return null
        parser.tokens.advance()
        return false
    }

    /**
     * Skips generic type constraints inside a `where` clause up to `{`, `}`, or `;`.
     */
    private fun skipWhereClause() {
        while (parser.tokens.kind != TokenKind.EOF) {
            if (isWhereTerminator(parser.tokens.kind))
                return
            if (parser.tokens.kind == TokenKind.LT)
                parser.headerAndAnnotations.skipAngleBrackets()
            else
                parser.tokens.advance()
        }
    }

    /**
     * Returns whether [kind] ends a `where` constraint clause.
     *
     * @param kind Current [TokenKind].
     * @return True for `{`, `}`, or `;`.
     */
    private fun isWhereTerminator(kind: TokenKind): Boolean =
        kind == TokenKind.LBRACE || kind == TokenKind.RBRACE || kind == TokenKind.SEMICOLON
}
