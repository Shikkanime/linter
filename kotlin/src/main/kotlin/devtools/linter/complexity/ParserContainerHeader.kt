package devtools.linter.complexity

import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer

/**
 * Parses enum entry declarations up to `;` or `}`, checking forbidden KDoc on each entry.
 *
 * @param scope Enclosing enum class scope.
 * @param openLine One-based opening line number of `{`.
 * @param baseIndent Expected leading indentation of the enum header.
 * @return True if an indentation violation was already emitted inside the enum body.
 */
internal fun KotlinComplexityParser.parseEnumEntries(
    scope: List<String>,
    openLine: Int,
    baseIndent: Int
): Boolean {
    var reportedInnerIndent = false
    while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RBRACE) {
        if (tokens.kind == TokenKind.SEMICOLON) {
            tokens.advance()
            return reportedInnerIndent
        }
        if (styleOptions.enabled && styleOptions.indentation)
            reportedInnerIndent = collector.checkBlockChildIndent(
                tokens = tokens,
                openLine = openLine,
                baseIndent = baseIndent,
                alreadyReported = reportedInnerIndent
            )
        val entryMeta = skipEnumEntryAnnotations()
        if (tokens.kind != TokenKind.IDENTIFIER)
            return reportedInnerIndent
        val entryStartToken = if (entryMeta.first >= 0)
            entryMeta.first
        else
            tokens.tokenIndex
        checkEnumEntryKDoc(scope, entryStartToken, entryMeta.second)
        val entryName = tokens.text
        tokens.advance()
        consumeEnumEntryTail(scope, entryName)
    }
    return reportedInnerIndent
}

/**
 * Skips annotations on an enum entry and captures its first token index and suppression status.
 *
 * @return Pair of first annotation token index (or `-1`) and whether `@Suppress` was present.
 */
internal fun KotlinComplexityParser.skipEnumEntryAnnotations(): Pair<Int, Boolean> {
    var firstToken = -1
    var suppressed = false
    while (tokens.kind == TokenKind.AT) {
        if (firstToken < 0)
            firstToken = tokens.tokenIndex
        if (skipAnnotationAndCaptureSuppress())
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
internal fun KotlinComplexityParser.checkEnumEntryKDoc(
    scope: List<String>,
    startToken: Int,
    suppressed: Boolean
) {
    if (!kdocOptions.enabled || !kdocOptions.forbidOnProperties || suppressed)
        return
    if (tokens.kdocBuffer?.isAttachedTo(startToken) == true) {
        collector.addKDoc(
            KDocViolation(
                displayPath,
                qualify(scope, tokens.text),
                tokens.line,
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
internal fun KotlinComplexityParser.consumeEnumEntryTail(scope: List<String>, entryName: String) {
    if (tokens.kind == TokenKind.LPAREN)
        skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
    if (tokens.kind == TokenKind.LBRACE) {
        val openLine = tokens.line
        val baseIndent = tokens.lineIndent
        tokens.advance()
        parseDeclarationBlock(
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
    if (tokens.kind == TokenKind.COMMA)
        tokens.advance()
}

/**
 * Skips type parameters, inspects the primary constructor, and skips supertypes/where clauses.
 *
 * @param classScope Qualified scope of the container being parsed.
 * @param classSuppressed True when the container is `@Suppress`-annotated.
 * @return True when the container header declared a supertype list.
 */
internal fun KotlinComplexityParser.skipContainerHeader(
    classScope: List<String>,
    classSuppressed: Boolean
): Boolean {
    if (tokens.kind == TokenKind.LT)
        skipAngleBrackets()

    skipOptionalPrimaryConstructor(classScope, classSuppressed)

    val hasSuperTypes = tokens.kind == TokenKind.COLON
    if (hasSuperTypes) {
        tokens.advance()
        skipSuperTypeList(classSuppressed)
    }

    if (tokens.kind == TokenKind.KW_WHERE) {
        tokens.advance()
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
internal fun KotlinComplexityParser.skipOptionalPrimaryConstructor(
    classScope: List<String>,
    classSuppressed: Boolean
) {
    if (tokens.kind == TokenKind.LPAREN) {
        inspectPrimaryConstructorParams(classScope, classSuppressed)
        return
    }
    if (tokens.hadNewlineBefore)
        return

    while (isConstructorModifierToken()) {
        if (tokens.hadNewlineBefore)
            return
        if (tokens.kind == TokenKind.AT)
            skipAnnotation()
        else
            tokens.advance()
    }
    if (tokens.kind == TokenKind.KW_CONSTRUCTOR) {
        tokens.advance()
        if (tokens.kind == TokenKind.LPAREN)
            inspectPrimaryConstructorParams(classScope, classSuppressed)
    }
}

/**
 * Returns whether the current token can precede `constructor` in a primary constructor header.
 *
 * @return True for `@` annotations or modifier words.
 */
internal fun KotlinComplexityParser.isConstructorModifierToken(): Boolean =
    tokens.kind == TokenKind.AT ||
        (tokens.kind == TokenKind.IDENTIFIER && isModifierWord(tokens.text))

/**
 * Scans primary constructor parameters for forbidden KDoc, DTO `= null` defaults, and calls.
 *
 * @param classScope Qualified scope of the owning class.
 * @param classSuppressed True when the owning class is `@Suppress`-annotated.
 */
internal fun KotlinComplexityParser.inspectPrimaryConstructorParams(
    classScope: List<String>,
    classSuppressed: Boolean
) {
    if (tokens.kind != TokenKind.LPAREN)
        return
    tokens.advance()
    while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.RPAREN) {
        val before = tokens.tokenIndex
        parsePrimaryConstructorParam(classScope, classSuppressed)
        if (tokens.kind == TokenKind.COMMA)
            tokens.advance()
        else if (tokens.tokenIndex == before)
            tokens.advance()
    }
    if (tokens.kind == TokenKind.RPAREN)
        tokens.advance()
}

/**
 * Parses a single primary constructor parameter, enforcing KDoc and DTO nullable default rules.
 *
 * @param classScope Qualified scope of the owning class.
 * @param classSuppressed True when the owning class is `@Suppress`-annotated.
 */
internal fun KotlinComplexityParser.parsePrimaryConstructorParam(
    classScope: List<String>,
    classSuppressed: Boolean
) {
    var paramStartToken = -1
    var paramSuppressed = classSuppressed
    var isProperty = false
    var isValProperty = false
    var isOverridable = false
    var lastName: String? = null
    var paramLine = tokens.line

    while (isParamHeaderToken()) {
        if (paramStartToken < 0)
            paramStartToken = tokens.tokenIndex
        when (tokens.kind) {
            TokenKind.AT -> {
                paramSuppressed = paramSuppressed || skipAnnotationAndCaptureSuppress()
                lastName = null
            }
            TokenKind.KW_VAL -> {
                isProperty = true
                isValProperty = true
                lastName = null
                tokens.advance()
            }
            TokenKind.KW_VAR -> {
                isProperty = true
                isValProperty = false
                lastName = null
                tokens.advance()
            }
            else -> {
                isOverridable = isOverridable || (!isProperty && isOverridableParamModifier())
                lastName = tokens.text
                paramLine = tokens.line
                tokens.advance()
            }
        }
    }

    recordImmutableConstructorParam(isValProperty, isOverridable, lastName)
    checkConstructorPropertyKDoc(classScope, lastName, paramLine, paramStartToken, isProperty, paramSuppressed)

    var isNullableType = false
    if (tokens.kind == TokenKind.COLON) {
        tokens.advance()
        isNullableType = skipConstructorParamType()
    }
    if (tokens.kind == TokenKind.EQ) {
        tokens.advance()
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
internal fun KotlinComplexityParser.recordImmutableConstructorParam(
    isValProperty: Boolean,
    isOverridable: Boolean,
    paramName: String?
) {
    if (!isValProperty || isOverridable || paramName == null)
        return
    if (containerStack.isNotEmpty())
        containerStack[containerStack.lastIndex].immutableValNames.add(paramName)
}

/**
 * Returns whether the current token belongs to the header/modifiers/name of a parameter.
 *
 * @return True for `@`, `val`, `var`, or identifiers.
 */
internal fun KotlinComplexityParser.isParamHeaderToken(): Boolean =
    tokens.kind == TokenKind.AT ||
        tokens.kind == TokenKind.KW_VAL ||
        tokens.kind == TokenKind.KW_VAR ||
        tokens.kind == TokenKind.IDENTIFIER

/**
 * Returns whether the current identifier modifier marks a constructor property overridable.
 *
 * @return True for `override`, `open`, or `abstract`.
 */
internal fun KotlinComplexityParser.isOverridableParamModifier(): Boolean =
    tokens.textEquals("override") ||
        tokens.textEquals("open") ||
        tokens.textEquals("abstract")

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
internal fun KotlinComplexityParser.checkConstructorPropertyKDoc(
    classScope: List<String>,
    paramName: String?,
    paramLine: Int,
    paramStartToken: Int,
    isProperty: Boolean,
    paramSuppressed: Boolean
) {
    if (!isProperty || paramName == null || paramSuppressed)
        return
    if (!kdocOptions.enabled || !kdocOptions.forbidOnProperties)
        return
    if (tokens.kdocBuffer?.isAttachedTo(paramStartToken) == true) {
        collector.addKDoc(
            KDocViolation(
                displayPath,
                qualify(classScope, paramName),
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
internal fun KotlinComplexityParser.skipConstructorParamType(): Boolean {
    var lastWasQuestion = false
    while (tokens.kind != TokenKind.EOF) {
        when (tokens.kind) {
            TokenKind.EQ, TokenKind.COMMA, TokenKind.RPAREN -> return lastWasQuestion
            TokenKind.LPAREN -> {
                skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                lastWasQuestion = false
            }
            TokenKind.LT -> {
                skipAngleBrackets()
                lastWasQuestion = false
            }
            TokenKind.LBRACKET -> {
                skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
                lastWasQuestion = false
            }
            TokenKind.AT -> skipAnnotation()
            TokenKind.QUESTION -> {
                tokens.advance()
                lastWasQuestion = true
            }
            else -> {
                tokens.advance()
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
internal fun KotlinComplexityParser.checkDtoConstructorNullableDefault(
    paramName: String?,
    isProperty: Boolean,
    isNullableType: Boolean,
    paramSuppressed: Boolean
) {
    if (tokens.kind != TokenKind.IDENTIFIER || !tokens.textEquals("null"))
        return
    val nullLine = tokens.line
    tokens.advance()
    val isSimpleNull = tokens.kind == TokenKind.COMMA || tokens.kind == TokenKind.RPAREN
    if (!isSimpleNull || !isProperty || !isNullableType)
        return
    if (isDtoNullableDefaultRuleActive(paramSuppressed)) {
        collector.addConvention(
            "dto-nullable-default",
            nullLine,
            "Nullable DTO property '${paramName ?: "<property>"}' must not declare '= null' default."
        )
    }
}

/**
 * Skips remaining tokens of a primary constructor default expression while tracking calls.
 */
internal fun KotlinComplexityParser.skipConstructorParamDefault() {
    var prevKind: TokenKind? = null
    while (tokens.kind != TokenKind.EOF) {
        val current = tokens.kind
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
internal fun KotlinComplexityParser.stepDefaultToken(current: TokenKind, prevKind: TokenKind?): TokenKind {
    when (current) {
        TokenKind.LPAREN -> {
            skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
            return TokenKind.RPAREN
        }
        TokenKind.LBRACE -> {
            skipBalanced(TokenKind.LBRACE, TokenKind.RBRACE)
            return TokenKind.RBRACE
        }
        TokenKind.LBRACKET -> {
            skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
            return TokenKind.RBRACKET
        }
        TokenKind.IDENTIFIER -> {
            if (functionTracker != null)
                recordBalancedIdentifierIfCallable(prevKind)
            else
                tokens.advance()
            return TokenKind.IDENTIFIER
        }
        else -> {
            tokens.advance()
            return current
        }
    }
}

/**
 * Skips a container's `: SuperType(...)` list and analyzes any `by` delegation expression.
 *
 * @param suppressed True when the container is `@Suppress`-annotated.
 */
internal fun KotlinComplexityParser.skipSuperTypeList(suppressed: Boolean) {
    var expectType = true
    while (tokens.kind != TokenKind.EOF) {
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
internal fun KotlinComplexityParser.isSuperTypeTerminator(expectType: Boolean): Boolean {
    val kind = tokens.kind
    if (kind == TokenKind.LBRACE || kind == TokenKind.KW_WHERE)
        return true
    if (kind == TokenKind.RBRACE || kind == TokenKind.SEMICOLON)
        return true
    return tokens.hadNewlineBefore && !expectType && kind != TokenKind.COMMA
}

/**
 * Advances one token or type argument group inside a supertype list.
 *
 * @param expectType True when a type name is expected next.
 * @param suppressed True when the container is `@Suppress`-annotated.
 * @return Updated `expectType` state, or null if the supertype list ended.
 */
internal fun KotlinComplexityParser.stepSuperTypeToken(expectType: Boolean, suppressed: Boolean): Boolean? =
    when (tokens.kind) {
        TokenKind.COMMA, TokenKind.DOT -> {
            tokens.advance()
            true
        }
        TokenKind.KW_BY -> {
            tokens.advance()
            createScorer(functionName = null, suppressed = suppressed)
                .skipSingleExpression(stopAtAccessor = false)
            false
        }
        TokenKind.LPAREN -> {
            skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
            false
        }
        TokenKind.LT -> {
            skipAngleBrackets()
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
internal fun KotlinComplexityParser.stepSuperTypeIdentifier(expectType: Boolean): Boolean? {
    if (!expectType)
        return null
    tokens.advance()
    return false
}

/**
 * Skips generic type constraints inside a `where` clause up to `{`, `}`, or `;`.
 */
internal fun KotlinComplexityParser.skipWhereClause() {
    while (tokens.kind != TokenKind.EOF) {
        if (isWhereTerminator(tokens.kind))
            return
        if (tokens.kind == TokenKind.LT)
            skipAngleBrackets()
        else
            tokens.advance()
    }
}

/**
 * Returns whether [kind] ends a `where` constraint clause.
 *
 * @param kind Current [TokenKind].
 * @return True for `{`, `}`, or `;`.
 */
internal fun KotlinComplexityParser.isWhereTerminator(kind: TokenKind): Boolean =
    kind == TokenKind.LBRACE || kind == TokenKind.RBRACE || kind == TokenKind.SEMICOLON
