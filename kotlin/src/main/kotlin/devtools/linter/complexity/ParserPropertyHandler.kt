package devtools.linter.complexity

import devtools.linter.ConstantOrderViolation
import devtools.linter.Increment
import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer

/**
 * Parses a `val`/`var` property declaration and checks KDoc, DTO defaults, visibility, and order.
 *
 * @param scope Enclosing container names.
 * @param state Pending declaration state.
 * @param orderState Enclosing block ordering state.
 */
internal fun KotlinComplexityParser.handlePropertyDeclaration(
    scope: List<String>,
    state: DeclarationState,
    orderState: BlockOrderState
) {
    markDeclarationStartIfUnset(state)
    val isVal = tokens.kind == TokenKind.KW_VAL
    val propLine = tokens.line
    val isConst = state.isConst
    val suppressed = state.suppressed
    val isOpenOrAbstract = state.isOpenOrAbstract
    val isOverride = state.isOverride
    val visibility = state.visibility
    val hasAttachedKDoc = isPropertyKDocForbidden(state)
    if (scope.isNotEmpty() && state.hasMockKPropertyAnnotation && !suppressed)
        orderState.sawMockKProperty = true

    val propName = parseProperty(suppressed)
    val propEndLine = tokens.previousLine
    recordInterfaceProperty(isVal)
    val immutableEligible = evaluateImmutablePropertyState(
        propName = propName,
        isVal = isVal,
        isOverride = isOverride,
        isOpenOrAbstract = isOpenOrAbstract,
        suppressed = suppressed
    )
    if (hasAttachedKDoc) {
        collector.addKDoc(
            KDocViolation(
                displayPath,
                qualify(scope, propName),
                propLine,
                KDocBuffer.FORBIDDEN_PROPERTY_KDOC
            )
        )
    }
    checkTopLevelInternalConvention(scope, visibility, suppressed, propName, propLine)
    if (lastPropNullableDefaultNull && isDtoNullableDefaultRuleActive(suppressed)) {
        collector.addConvention(
            "dto-nullable-default",
            propLine,
            "Nullable DTO property '$propName' must not declare '= null' default."
        )
    }
    recordPropertyOrder(scope, propName, propLine, isVal, isConst, suppressed, orderState)
    resetNonPropertyDeclarationState(state)
    state.lastPropertyName = propName
    state.lastPropertyEndLine = propEndLine
    state.lastPropertyIsImmutableEligible = immutableEligible
    state.lastPropertySuppressed = suppressed
}

/**
 * Records an initialized immutable container `val` and returns whether an uninitialized `val`
 * is eligible for `immutable-val-getter` inspection.
 *
 * @param propName Declared property identifier.
 * @param isVal True when declared with `val`.
 * @param isOverride True when annotated/modified with `override`.
 * @param isOpenOrAbstract True when modified with `open` or `abstract`.
 * @param suppressed True when `@Suppress` applies to the property.
 * @return True when a trailing `get()` accessor should be checked as a pure getter.
 */
internal fun KotlinComplexityParser.evaluateImmutablePropertyState(
    propName: String,
    isVal: Boolean,
    isOverride: Boolean,
    isOpenOrAbstract: Boolean,
    suppressed: Boolean
): Boolean {
    val baseImmutable = isVal && !isOverride && !isOpenOrAbstract
    if (baseImmutable && lastPropHasInitializer && containerStack.isNotEmpty())
        containerStack[containerStack.lastIndex].immutableValNames.add(propName)
    return baseImmutable && !lastPropHasInitializer && !suppressed
}

/**
 * Checks whether a KDoc block is attached to the current property when forbidden by [kdocOptions].
 *
 * @param state Pending declaration state holding [DeclarationState.startTokenIndex].
 * @return True when a forbidden property KDoc violation applies.
 */
internal fun KotlinComplexityParser.isPropertyKDocForbidden(state: DeclarationState): Boolean {
    if (!kdocOptions.enabled || !kdocOptions.forbidOnProperties || state.suppressed)
        return false
    return tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true
}

/**
 * Returns whether DTO nullable `= null` default checks are active for the current property.
 *
 * @param suppressed True when the declaration or enclosing class is `@Suppress`-annotated.
 * @return True when `dto-nullable-default` should be enforced.
 */
internal fun KotlinComplexityParser.isDtoNullableDefaultRuleActive(suppressed: Boolean): Boolean =
    conventionOptions.enabled &&
        conventionOptions.isDtoFile &&
        !suppressed &&
        conventionOptions.forbidDtoNullableDefaults

/**
 * Reports missing `internal` visibility on top-level declarations under configured internal paths.
 *
 * @param scope Enclosing container names (empty for top-level declarations).
 * @param visibility Resolved visibility modifier.
 * @param suppressed True when annotated with `@Suppress`.
 * @param name Declared symbol name.
 * @param line Declaration line number.
 */
internal fun KotlinComplexityParser.checkTopLevelInternalConvention(
    scope: List<String>,
    visibility: String,
    suppressed: Boolean,
    name: String,
    line: Int
) {
    if (scope.isNotEmpty() || !conventionOptions.enabled || suppressed)
        return
    if (conventionOptions.requireInternalTopLevel && visibility == "public") {
        collector.addConvention(
            "internal-visibility",
            line,
            "Top-level declaration '$name' under '${conventionOptions.internalPathLabel}' " +
                "must be declared 'internal'."
        )
    }
}

/**
 * Updates container ordering state for a property and emits [ConstantOrderViolation] when late.
 *
 * @param scope Enclosing container names.
 * @param propName Declared property identifier.
 * @param propLine Line number of the `val`/`var` keyword.
 * @param isVal True when declared with `val`.
 * @param isConst True when modified with `const`.
 * @param suppressed True when annotated with `@Suppress`.
 * @param orderState Enclosing block ordering state.
 */
internal fun KotlinComplexityParser.recordPropertyOrder(
    scope: List<String>,
    propName: String,
    propLine: Int,
    isVal: Boolean,
    isConst: Boolean,
    suppressed: Boolean,
    orderState: BlockOrderState
) {
    orderState.seenNonNestedMember = true
    val isConstant = isVal && (isConst || isConstantName(propName))
    if (!isConstant) {
        orderState.seenNonConstantMember = true
        return
    }
    orderState.foundConstant = true
    if (!checkConstantOrder || scope.isEmpty() || suppressed)
        return
    if (orderState.seenNonConstantMember) {
        collector.addConstantOrder(
            ConstantOrderViolation(
                path = displayPath,
                containerName = scope.joinToString("."),
                memberName = propName,
                line = propLine
            )
        )
    }
}

/**
 * Returns whether [name] follows `UPPER_SNAKE_CASE` constant naming.
 *
 * @param name Declared property identifier.
 * @return True when [name] is at least 2 uppercase/digit/underscore chars starting with `A..Z`.
 */
internal fun KotlinComplexityParser.isConstantName(name: String): Boolean {
    if (name.length < 2 || name[0] !in 'A'..'Z')
        return false
    for (index in 1 until name.length) {
        val ch = name[index]
        if (ch !in 'A'..'Z' && ch !in '0'..'9' && ch != '_')
            return false
    }
    return true
}

/**
 * Parses a property name, optional type annotation, and initializer/delegate expression.
 *
 * @param suppressed True when `@Suppress` applies to the property.
 * @return Parsed property identifier.
 */
internal fun KotlinComplexityParser.parseProperty(suppressed: Boolean): String {
    lastPropNullableDefaultNull = false
    tokens.advance()
    if (tokens.kind == TokenKind.LT)
        skipAngleBrackets()

    val propName = readPropertyName()
    lastPropNullableDefaultNull = skipPropertyTypeAndInitializer(suppressed)
    return propName
}

/**
 * Reads the simple name (or destructuring placeholder) of a `val`/`var` declaration.
 *
 * @return Declared property identifier.
 */
internal fun KotlinComplexityParser.readPropertyName(): String {
    if (tokens.kind == TokenKind.LPAREN) {
        skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        return "(destructured)"
    }
    var lastName: String? = null
    while (tokens.kind != TokenKind.EOF) {
        when (tokens.kind) {
            TokenKind.COLON, TokenKind.EQ, TokenKind.KW_BY,
            TokenKind.SEMICOLON, TokenKind.RBRACE -> return lastName ?: "<property>"
            TokenKind.LT -> skipAngleBrackets()
            TokenKind.LPAREN -> {
                if (tokens.hadNewlineBefore)
                    return lastName ?: "<property>"
                skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
            }
            TokenKind.IDENTIFIER -> {
                if (tokens.hadNewlineBefore && lastName != null)
                    return lastName
                lastName = tokens.text
                tokens.advance()
            }
            TokenKind.DOT -> tokens.advance()
            else -> {
                if (tokens.hadNewlineBefore && lastName != null)
                    return lastName
                tokens.advance()
            }
        }
    }
    return lastName ?: "<property>"
}

/**
 * Skips a property's optional `: Type` and `= init` / `by delegate` and detects nullable `= null`.
 *
 * @param suppressed True when `@Suppress` applies to the property.
 * @return True when the property has a nullable top-level type initialized directly to `null`.
 */
internal fun KotlinComplexityParser.skipPropertyTypeAndInitializer(suppressed: Boolean): Boolean {
    var isNullableType = false
    if (tokens.kind == TokenKind.COLON) {
        tokens.advance()
        isNullableType = skipTypeReference()
    }
    var initializedToNull = false
    lastPropHasInitializer = tokens.kind == TokenKind.EQ || tokens.kind == TokenKind.KW_BY
    if (lastPropHasInitializer) {
        val isEq = tokens.kind == TokenKind.EQ
        tokens.advance()
        if (isEq && tokens.kind == TokenKind.IDENTIFIER && tokens.textEquals("null")) {
            tokens.advance()
            initializedToNull = isSimpleInitializerEnd()
        }
        if (!initializedToNull)
            skipPropertyInitializerExpression(suppressed)
    }
    if (tokens.kind == TokenKind.SEMICOLON)
        tokens.advance()
    return isNullableType && initializedToNull
}

/**
 * Checks whether the token after `= null` cleanly ends the property initializer.
 *
 * @return True when no member access or operator continues the `null` literal.
 */
internal fun KotlinComplexityParser.isSimpleInitializerEnd(): Boolean {
    val k = tokens.kind
    if (k == TokenKind.EOF || k == TokenKind.RBRACE || k == TokenKind.SEMICOLON)
        return true
    if (!tokens.hadNewlineBefore)
        return false
    return k != TokenKind.DOT &&
        k != TokenKind.SAFE_DOT &&
        k != TokenKind.DOUBLE_COLON &&
        k != TokenKind.OPERATOR
}

/**
 * Skips a Kotlin type reference while tracking whether its top-level form ends with `?`.
 *
 * @return True when the top-level type reference is nullable (`?`).
 */
internal fun KotlinComplexityParser.skipTypeReference(): Boolean {
    var expectMore = true
    var lastTopLevelIsQuestion = false
    while (tokens.kind != TokenKind.EOF) {
        if (tokens.hadNewlineBefore && !expectMore && !isTypeContinuation(tokens.kind))
            return lastTopLevelIsQuestion
        when (tokens.kind) {
            TokenKind.EQ, TokenKind.KW_BY, TokenKind.SEMICOLON, TokenKind.RBRACE ->
                return lastTopLevelIsQuestion
            TokenKind.LPAREN -> {
                skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                expectMore = false
                lastTopLevelIsQuestion = false
            }
            TokenKind.LT -> {
                skipAngleBrackets()
                expectMore = false
                lastTopLevelIsQuestion = false
            }
            TokenKind.DOT, TokenKind.ARROW -> {
                tokens.advance()
                expectMore = true
                lastTopLevelIsQuestion = false
            }
            TokenKind.AT -> {
                if (!expectMore)
                    return lastTopLevelIsQuestion
                skipAnnotation()
            }
            TokenKind.IDENTIFIER -> {
                if (!expectMore)
                    return lastTopLevelIsQuestion
                tokens.advance()
                expectMore = false
                lastTopLevelIsQuestion = false
            }
            TokenKind.QUESTION -> {
                tokens.advance()
                expectMore = false
                lastTopLevelIsQuestion = true
            }
            TokenKind.LITERAL, TokenKind.DOUBLE_BANG, TokenKind.OPERATOR -> {
                tokens.advance()
                expectMore = false
                lastTopLevelIsQuestion = false
            }
            else -> return lastTopLevelIsQuestion
        }
    }
    return lastTopLevelIsQuestion
}

/**
 * Returns whether [kind] continues a multiline type reference (`->` or `.`).
 *
 * @param kind Current [TokenKind].
 * @return True for `.` or `->`.
 */
internal fun KotlinComplexityParser.isTypeContinuation(kind: TokenKind): Boolean =
    kind == TokenKind.DOT || kind == TokenKind.ARROW

/**
 * Skips a property initializer expression while running style and MockK checks unless [suppressed].
 *
 * @param suppressed True when `@Suppress` applies to the property.
 */
internal fun KotlinComplexityParser.skipPropertyInitializerExpression(suppressed: Boolean) {
    createScorer(functionName = null, suppressed = suppressed)
        .skipSingleExpression(stopAtAccessor = true)
}

/**
 * Parses a property `get` or `set` accessor, checking expression-body layout and complexity.
 *
 * @param scope Enclosing container names.
 * @param propName Owning property identifier.
 * @param suppressed True when `@Suppress` applies to the accessor or property.
 * @param immutableEligible True when the property is a non-overridable uninitialized `val`.
 * @param accessorIndent Leading indentation of the accessor header.
 */
internal fun KotlinComplexityParser.parsePropertyAccessor(
    scope: List<String>,
    propName: String,
    suppressed: Boolean,
    immutableEligible: Boolean,
    accessorIndent: Int
) {
    val accessorWord = tokens.text
    val accessorLine = tokens.line
    tokens.advance()
    if (tokens.kind != TokenKind.LPAREN)
        return
    skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)

    val bodyStart = seekFunctionBodyStart()
    if (bodyStart == TokenKind.LBRACE) {
        recordInterfacePropertyAccessor(accessorWord)
        val increments = scoreFunctionBody(
            functionName = null,
            isBlock = true,
            suppressed = suppressed,
            baseIndent = minOf(accessorIndent, tokens.lineIndent)
        )
        if (scoreComplexity)
            recordReport(scope, "$propName.$accessorWord", accessorLine, increments)
    } else if (bodyStart == TokenKind.EQ) {
        recordInterfacePropertyAccessor(accessorWord)
        val eqLine = tokens.line
        tokens.advance()
        if (isExpressionBodySameLineViolation(eqLine, suppressed)) {
            collector.addStyle(
                "expression-body-newline",
                eqLine,
                "Expression body of '$propName.$accessorWord' must start on the line following '='."
            )
        }
        val increments = scoreAndInspectExpressionGetter(
            propName = propName,
            accessorWord = accessorWord,
            accessorLine = accessorLine,
            suppressed = suppressed,
            immutableEligible = immutableEligible
        )
        if (scoreComplexity)
            recordReport(scope, "$propName.$accessorWord", accessorLine, increments)
    }
}

/**
 * Scores an expression-body property accessor while checking `immutable-val-getter` if eligible.
 *
 * @param propName Owning property identifier.
 * @param accessorWord Accessor keyword (`get` or `set`).
 * @param accessorLine One-based line number of the accessor.
 * @param suppressed True when `@Suppress` applies to the property or accessor.
 * @param immutableEligible True when the property is a non-open, non-override `val` without initializer.
 * @return Complexity increments recorded in the getter expression.
 */
internal fun KotlinComplexityParser.scoreAndInspectExpressionGetter(
    propName: String,
    accessorWord: String,
    accessorLine: Int,
    suppressed: Boolean,
    immutableEligible: Boolean
): List<Increment> {
    val container = resolveImmutableGetterTarget(accessorWord, suppressed, immutableEligible)
    if (container == null)
        return scoreFunctionBody(
            functionName = null,
            isBlock = false,
            stopAtAccessor = true,
            suppressed = suppressed
        )
    immutableGetterInspector.reset(container, tokens)
    tokens.extraTokenObserver = immutableGetterInspector
    val increments = try {
        scoreFunctionBody(
            functionName = null,
            isBlock = false,
            stopAtAccessor = true,
            suppressed = suppressed
        )
    } finally {
        tokens.extraTokenObserver = null
    }
    if (immutableGetterInspector.finish(tokens)) {
        collector.addStyle(
            "immutable-val-getter",
            accessorLine,
            "Property getter '$propName.get()' depends only on immutable properties; " +
                "initialize '$propName' directly as a 'val' instead."
        )
        container.immutableValNames.add(propName)
    }
    return increments
}

/**
 * Returns the enclosing [ContainerValState] when `immutable-val-getter` applies to this accessor.
 *
 * @param accessorWord Accessor keyword (`get` or `set`).
 * @param suppressed True when `@Suppress` applies to the property or accessor.
 * @param immutableEligible True when the owning property is eligible for direct initialization.
 * @return Enclosing container state, or null when the check is not applicable.
 */
internal fun KotlinComplexityParser.resolveImmutableGetterTarget(
    accessorWord: String,
    suppressed: Boolean,
    immutableEligible: Boolean
): ContainerValState? {
    if (accessorWord != "get" || !styleOptions.enabled || !styleOptions.immutableValGetter)
        return null
    if (suppressed || !immutableEligible || containerStack.isEmpty())
        return null
    val container = containerStack[containerStack.lastIndex]
    if (container.isInterface || container.isSerializable)
        return null
    return container
}

/**
 * Parses a secondary `constructor` delegation header and body block.
 *
 * @param scope Enclosing class scope.
 * @param suppressed True when `@Suppress` applies to the constructor.
 */
internal fun KotlinComplexityParser.parseSecondaryConstructor(scope: List<String>, suppressed: Boolean) {
    val ctorLine = tokens.line
    val ctorIndent = tokens.lineIndent
    tokens.advance()
    if (tokens.kind == TokenKind.LPAREN)
        skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)

    if (tokens.kind == TokenKind.COLON) {
        tokens.advance()
        while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.LBRACE) {
            if (tokens.kind == TokenKind.LPAREN)
                skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
            else if (tokens.hadNewlineBefore || tokens.kind == TokenKind.RBRACE)
                return
            else
                tokens.advance()
        }
    }

    if (tokens.kind == TokenKind.LBRACE) {
        val increments = scoreFunctionBody(
            functionName = null,
            isBlock = true,
            suppressed = suppressed,
            baseIndent = minOf(ctorIndent, tokens.lineIndent)
        )
        if (scoreComplexity)
            recordReport(scope, "<init>", ctorLine, increments)
    }
}

/**
 * Parses a class `init { ... }` block and records its cognitive complexity report.
 *
 * @param scope Enclosing class scope.
 * @param suppressed True when `@Suppress` applies to the initializer.
 */
internal fun KotlinComplexityParser.parseClassInitializer(scope: List<String>, suppressed: Boolean) {
    val initLine = tokens.line
    val initIndent = tokens.lineIndent
    tokens.advance()
    if (tokens.kind == TokenKind.LBRACE) {
        val increments = scoreFunctionBody(
            functionName = null,
            isBlock = true,
            suppressed = suppressed,
            baseIndent = minOf(initIndent, tokens.lineIndent)
        )
        if (scoreComplexity)
            recordReport(scope, "init", initLine, increments)
    }
}

/**
 * Skips a `typealias` declaration and its aliased type reference.
 */
internal fun KotlinComplexityParser.skipTypeAlias() {
    tokens.advance()
    while (tokens.kind != TokenKind.EOF && tokens.kind != TokenKind.EQ)
        tokens.advance()
    if (tokens.kind == TokenKind.EQ) {
        tokens.advance()
        skipTypeReference()
    }
}
