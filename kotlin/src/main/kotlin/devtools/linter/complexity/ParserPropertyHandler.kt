package devtools.linter.complexity
import devtools.linter.ConstantOrderViolation
import devtools.linter.Increment
import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer

internal class ParserPropertyHandler(private val parser: KotlinComplexityParser) {
    private data class PropertyNameScan(
        var lastName: String? = null,
        var nullable: Boolean = false,
        var specialized: Boolean = false
    )

    /**
     * Parses a `val`/`var` property declaration and checks KDoc, DTO defaults, visibility, and order.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     * @param orderState Enclosing block ordering state.
     */
    fun handlePropertyDeclaration(
        scope: List<String>,
        state: DeclarationState,
        orderState: BlockOrderState
    ) {
        parser.markDeclarationStartIfUnset(state)
        val isVal = parser.tokens.kind == TokenKind.KW_VAL
        val propLine = parser.tokens.line
        val isConst = state.isConst
        val suppressed = state.suppressed
        val isOpenOrAbstract = state.isOpenOrAbstract
        val isOverride = state.isOverride
        val visibility = state.visibility
        val hasAttachedKDoc = isPropertyKDocForbidden(state)
        if (scope.isNotEmpty() && state.hasMockKPropertyAnnotation && !suppressed)
            orderState.sawMockKProperty = true

        val propName = parseProperty(suppressed)
        val propEndLine = parser.tokens.previousLine
        recordExtensionPropertyIfEligible(
            isOverride = isOverride,
            suppressed = suppressed,
            propName = propName,
            propLine = propLine
        )
        parser.containerHandler.recordInterfaceProperty(isVal)
        val immutableEligible = evaluateImmutablePropertyState(
            propName = propName,
            isVal = isVal,
            isOverride = isOverride,
            isOpenOrAbstract = isOpenOrAbstract,
            suppressed = suppressed
        )
        if (hasAttachedKDoc) {
            parser.collector.addKDoc(
                KDocViolation(
                    parser.displayPath,
                    parser.qualify(scope, propName),
                    propLine,
                    KDocBuffer.FORBIDDEN_PROPERTY_KDOC
                )
            )
        }
        checkTopLevelInternalConvention(scope, visibility, suppressed, propName, propLine)
        if (parser.lastPropNullableDefaultNull && isDtoNullableDefaultRuleActive(suppressed)) {
            parser.collector.addConvention(
                "dto-nullable-default",
                propLine,
                "Nullable DTO property '$propName' must not declare '= null' default."
            )
        }
        recordPropertyOrder(scope, propName, propLine, isVal, isConst, suppressed, orderState)
        parser.headerAndAnnotations.resetNonPropertyDeclarationState(state)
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
    private fun evaluateImmutablePropertyState(
        propName: String,
        isVal: Boolean,
        isOverride: Boolean,
        isOpenOrAbstract: Boolean,
        suppressed: Boolean
    ): Boolean {
        val baseImmutable = isVal && !isOverride && !isOpenOrAbstract
        if (baseImmutable && parser.lastPropHasInitializer && parser.containerStack.isNotEmpty())
            parser.containerStack[parser.containerStack.lastIndex].immutableValNames.add(propName)
        return baseImmutable && !parser.lastPropHasInitializer && !suppressed
    }

    /**
     * Checks whether a KDoc block is attached to the current property when forbidden by [kdocOptions].
     *
     * @param state Pending declaration state holding [DeclarationState.startTokenIndex].
     * @return True when a forbidden property KDoc violation applies.
     */
    private fun isPropertyKDocForbidden(state: DeclarationState): Boolean {
        if (!parser.kdocOptions.enabled || !parser.kdocOptions.forbidOnProperties || state.suppressed)
            return false
        return parser.tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true
    }

    /**
     * Returns whether DTO nullable `= null` default checks are active for the current property.
     *
     * @param suppressed True when the declaration or enclosing class is `@Suppress`-annotated.
     * @return True when `dto-nullable-default` should be enforced.
     */
    fun isDtoNullableDefaultRuleActive(suppressed: Boolean): Boolean =
        parser.conventionOptions.enabled &&
            parser.conventionOptions.isDtoFile &&
            !suppressed &&
            parser.conventionOptions.forbidDtoNullableDefaults

    /**
     * Reports missing `internal` visibility on top-level declarations under configured internal paths.
     *
     * @param scope Enclosing container names (empty for top-level declarations).
     * @param visibility Resolved visibility modifier.
     * @param suppressed True when annotated with `@Suppress`.
     * @param name Declared symbol name.
     * @param line Declaration line number.
     */
    fun checkTopLevelInternalConvention(
        scope: List<String>,
        visibility: String,
        suppressed: Boolean,
        name: String,
        line: Int
    ) {
        if (scope.isNotEmpty() || !parser.conventionOptions.enabled || suppressed)
            return
        if (parser.conventionOptions.requireInternalTopLevel && visibility == "public") {
            parser.collector.addConvention(
                "internal-visibility",
                line,
                "Top-level declaration '$name' under '${parser.conventionOptions.internalPathLabel}' " +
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
    private fun recordPropertyOrder(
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
        if (!parser.checkConstantOrder || scope.isEmpty() || suppressed)
            return
        if (orderState.seenNonConstantMember) {
            parser.collector.addConstantOrder(
                ConstantOrderViolation(
                    path = parser.displayPath,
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
    private fun isConstantName(name: String): Boolean {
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
     * Records an extension property declaration when eligible for `same-module-extension` checks.
     *
     * @param isOverride True when marked with `override`.
     * @param suppressed True when `@Suppress` applies to the property.
     * @param propName Declared property identifier.
     * @param propLine One-based line number of the `val`/`var` keyword.
     */
    private fun recordExtensionPropertyIfEligible(
        isOverride: Boolean,
        suppressed: Boolean,
        propName: String,
        propLine: Int
    ) {
        if (!parser.styleOptions.enabled || !parser.styleOptions.sameModuleExtension)
            return
        if (isOverride || suppressed)
            return
        val receiverSimple = parser.lastPropReceiverSimple ?: return
        val receiverQualified = parser.lastPropReceiverQualified ?: return
        val inInterface = parser.containerStack.isNotEmpty() &&
            parser.containerStack[parser.containerStack.lastIndex].isInterface
        if (inInterface)
            return
        val target = parser.extensionDeclarations
            ?: ArrayList<ExtensionDeclaration>(4)
                .also { parser.extensionDeclarations = it }
        target.add(
            ExtensionDeclaration(
                path = parser.displayPath,
                packageName = parser.currentPackageName,
                moduleRoot = parser.moduleRoot,
                receiverSimpleName = receiverSimple,
                receiverQualifiedName = receiverQualified,
                memberName = propName,
                line = propLine
            )
        )
    }

    /**
     * Parses a property name, optional type annotation, and initializer/delegate expression.
     *
     * @param suppressed True when `@Suppress` applies to the property.
     * @return Parsed property identifier.
     */
    private fun parseProperty(suppressed: Boolean): String {
        parser.lastPropNullableDefaultNull = false
        parser.lastPropReceiverSimple = null
        parser.lastPropReceiverQualified = null
        val trackExt = parser.styleOptions.enabled && parser.styleOptions.sameModuleExtension
        val typeParams = parser.fnTypeParamScratch
        typeParams.clear()
        parser.tokens.advance()
        val hasBoundedTypeParam = if (parser.tokens.kind == TokenKind.LT) {
            if (trackExt)
                parser.functionSignature.readTypeParamsForExtension(typeParams)
            else {
                parser.headerAndAnnotations.skipAngleBrackets()
                false
            }
        } else {
            false
        }

        val propName = readPropertyName(trackExt, typeParams, hasBoundedTypeParam)
        parser.lastPropNullableDefaultNull = skipPropertyTypeAndInitializer(suppressed)
        return propName
    }

    /**
     * Reads the simple name (or destructuring placeholder) of a `val`/`var` declaration.
     *
     * @param trackExt True when capturing extension property receivers.
     * @param typeParams Unconstrained type parameters declared on the property.
     * @param hasBoundedTypeParam True when any property type parameter has a `:` upper bound.
     * @return Declared property identifier.
     */
    private fun readPropertyName(
        trackExt: Boolean,
        typeParams: List<String>,
        hasBoundedTypeParam: Boolean
    ): String {
        if (parser.tokens.kind == TokenKind.LPAREN) {
            parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
            return "(destructured)"
        }
        val segments = parser.receiverSegmentsScratch
        segments.clear()
        val scan = PropertyNameScan(specialized = hasBoundedTypeParam)
        while (parser.tokens.kind != TokenKind.EOF) {
            if (!stepPropertyNameToken(scan, trackExt, typeParams, segments))
                break
        }
        storePropertyExtensionReceiver(trackExt, segments, scan)
        return scan.lastName ?: "<property>"
    }

    /**
     * Processes one token inside a property receiver/name header.
     *
     * @param scan Mutable property name/receiver scanning state.
     * @param trackExt True when capturing extension property receivers.
     * @param typeParams Unconstrained type parameters declared on the property.
     * @param segments Reusable list collecting receiver/property segments.
     * @return True to continue scanning, false when the property name section ends.
     */
    private fun stepPropertyNameToken(
        scan: PropertyNameScan,
        trackExt: Boolean,
        typeParams: List<String>,
        segments: ArrayList<String>
    ): Boolean {
        when (parser.tokens.kind) {
            TokenKind.COLON, TokenKind.EQ, TokenKind.KW_BY,
            TokenKind.SEMICOLON, TokenKind.RBRACE -> return false
            TokenKind.LT -> handlePropertyTypeArgs(scan, trackExt, typeParams)
            TokenKind.LPAREN -> return handlePropertyLParen()
            TokenKind.QUESTION, TokenKind.SAFE_DOT -> {
                if (trackExt)
                    scan.nullable = true
                parser.tokens.advance()
            }
            TokenKind.IDENTIFIER -> return handlePropertyIdentifier(scan, trackExt, segments)
            TokenKind.DOT -> parser.tokens.advance()
            else -> return handlePropertyOtherToken(scan)
        }
        return true
    }

    /**
     * Handles `<...>` type arguments inside a property receiver header.
     *
     * @param scan Mutable property name/receiver scanning state.
     * @param trackExt True when checking whether type arguments specialize the receiver.
     * @param typeParams Unconstrained type parameters declared on the property.
     */
    private fun handlePropertyTypeArgs(
        scan: PropertyNameScan,
        trackExt: Boolean,
        typeParams: List<String>
    ) {
        if (!trackExt) {
            parser.headerAndAnnotations.skipAngleBrackets()
            return
        }
        if (parser.functionSignature.isSpecializedTypeArgs(typeParams))
            scan.specialized = true
    }

    /**
     * Handles `(` inside a property header, terminating if it starts a following line.
     *
     * @return True when balanced group was skipped, false when terminating.
     */
    private fun handlePropertyLParen(): Boolean {
        if (parser.tokens.hadNewlineBefore)
            return false
        parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        return true
    }

    /**
     * Records an identifier segment inside a property header.
     *
     * @param scan Mutable property name/receiver scanning state.
     * @param trackExt True when collecting receiver segments.
     * @param segments Reusable list collecting receiver/property segments.
     * @return True to continue scanning, false at a newline after a name was seen.
     */
    private fun handlePropertyIdentifier(
        scan: PropertyNameScan,
        trackExt: Boolean,
        segments: ArrayList<String>
    ): Boolean {
        if (parser.tokens.hadNewlineBefore && scan.lastName != null)
            return false
        val text = parser.tokens.text
        scan.lastName = text
        if (trackExt)
            segments.add(text)
        parser.tokens.advance()
        return true
    }

    /**
     * Advances past non-identifier tokens inside a property header unless ending after a newline.
     *
     * @param scan Mutable property name/receiver scanning state.
     * @return True to continue scanning, false when terminating.
     */
    private fun handlePropertyOtherToken(scan: PropertyNameScan): Boolean {
        if (parser.tokens.hadNewlineBefore && scan.lastName != null)
            return false
        parser.tokens.advance()
        return true
    }

    /**
     * Stores captured property extension receiver metadata when non-nullable and unspecialized.
     *
     * @param trackExt True when extension tracking is enabled.
     * @param segments Collected receiver/property identifier segments.
     * @param scan Scanning state with nullability and specialization flags.
     */
    private fun storePropertyExtensionReceiver(
        trackExt: Boolean,
        segments: List<String>,
        scan: PropertyNameScan
    ) {
        if (!trackExt || segments.size < 2)
            return
        if (scan.nullable || scan.specialized)
            return
        val receiverCount = segments.size - 1
        parser.lastPropReceiverSimple = segments[receiverCount - 1]
        parser.lastPropReceiverQualified = segments.subList(0, receiverCount)
            .joinToString(".")
    }

    /**
     * Skips a property's optional `: Type` and `= init` / `by delegate` and detects nullable `= null`.
     *
     * @param suppressed True when `@Suppress` applies to the property.
     * @return True when the property has a nullable top-level type initialized directly to `null`.
     */
    private fun skipPropertyTypeAndInitializer(suppressed: Boolean): Boolean {
        var isNullableType = false
        if (parser.tokens.kind == TokenKind.COLON) {
            parser.tokens.advance()
            isNullableType = skipTypeReference()
        }
        var initializedToNull = false
        parser.lastPropHasInitializer = parser.tokens.kind == TokenKind.EQ || parser.tokens.kind == TokenKind.KW_BY
        if (parser.lastPropHasInitializer) {
            val isEq = parser.tokens.kind == TokenKind.EQ
            parser.tokens.advance()
            if (isEq && parser.tokens.kind == TokenKind.IDENTIFIER && parser.tokens.textEquals("null")) {
                parser.tokens.advance()
                initializedToNull = isSimpleInitializerEnd()
            }
            if (!initializedToNull)
                skipPropertyInitializerExpression(suppressed)
        }
        if (parser.tokens.kind == TokenKind.SEMICOLON)
            parser.tokens.advance()
        return isNullableType && initializedToNull
    }

    /**
     * Checks whether the token after `= null` cleanly ends the property initializer.
     *
     * @return True when no member access or operator continues the `null` literal.
     */
    private fun isSimpleInitializerEnd(): Boolean {
        val k = parser.tokens.kind
        if (k == TokenKind.EOF || k == TokenKind.RBRACE || k == TokenKind.SEMICOLON)
            return true
        if (!parser.tokens.hadNewlineBefore)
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
    fun skipTypeReference(): Boolean {
        var expectMore = true
        var lastTopLevelIsQuestion = false
        while (parser.tokens.kind != TokenKind.EOF) {
            if (parser.tokens.hadNewlineBefore && !expectMore && !isTypeContinuation(parser.tokens.kind))
                return lastTopLevelIsQuestion
            when (parser.tokens.kind) {
                TokenKind.EQ, TokenKind.KW_BY, TokenKind.SEMICOLON, TokenKind.RBRACE ->
                    return lastTopLevelIsQuestion
                TokenKind.LPAREN -> {
                    parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                    expectMore = false
                    lastTopLevelIsQuestion = false
                }
                TokenKind.LT -> {
                    parser.headerAndAnnotations.skipAngleBrackets()
                    expectMore = false
                    lastTopLevelIsQuestion = false
                }
                TokenKind.DOT, TokenKind.ARROW -> {
                    parser.tokens.advance()
                    expectMore = true
                    lastTopLevelIsQuestion = false
                }
                TokenKind.AT -> {
                    if (!expectMore)
                        return lastTopLevelIsQuestion
                    parser.headerAndAnnotations.skipAnnotation()
                }
                TokenKind.IDENTIFIER -> {
                    if (!expectMore)
                        return lastTopLevelIsQuestion
                    parser.tokens.advance()
                    expectMore = false
                    lastTopLevelIsQuestion = false
                }
                TokenKind.QUESTION -> {
                    parser.tokens.advance()
                    expectMore = false
                    lastTopLevelIsQuestion = true
                }
                TokenKind.LITERAL, TokenKind.DOUBLE_BANG, TokenKind.OPERATOR -> {
                    parser.tokens.advance()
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
    private fun isTypeContinuation(kind: TokenKind): Boolean =
        kind == TokenKind.DOT || kind == TokenKind.ARROW

    /**
     * Skips a property initializer expression while running style and MockK checks unless [suppressed].
     *
     * @param suppressed True when `@Suppress` applies to the property.
     */
    private fun skipPropertyInitializerExpression(suppressed: Boolean) {
        parser.createScorer(functionName = null, suppressed = suppressed)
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
    fun parsePropertyAccessor(
        scope: List<String>,
        propName: String,
        suppressed: Boolean,
        immutableEligible: Boolean,
        accessorIndent: Int
    ) {
        val accessorWord = parser.tokens.text
        val accessorLine = parser.tokens.line
        parser.tokens.advance()
        if (parser.tokens.kind != TokenKind.LPAREN)
            return
        parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)

        val bodyStart = parser.functionSignature.seekFunctionBodyStart()
        if (bodyStart == TokenKind.LBRACE) {
            parser.containerHandler.recordInterfacePropertyAccessor(accessorWord)
            val increments = parser.scoreFunctionBody(
                functionName = null,
                isBlock = true,
                suppressed = suppressed,
                baseIndent = minOf(accessorIndent, parser.tokens.lineIndent)
            )
            if (parser.scoreComplexity)
                parser.recordReport(scope, "$propName.$accessorWord", accessorLine, increments)
        } else if (bodyStart == TokenKind.EQ) {
            parser.containerHandler.recordInterfacePropertyAccessor(accessorWord)
            val eqLine = parser.tokens.line
            parser.tokens.advance()
            if (parser.functionHandler.isExpressionBodySameLineViolation(eqLine, suppressed)) {
                parser.collector.addStyle(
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
            if (parser.scoreComplexity)
                parser.recordReport(scope, "$propName.$accessorWord", accessorLine, increments)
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
    private fun scoreAndInspectExpressionGetter(
        propName: String,
        accessorWord: String,
        accessorLine: Int,
        suppressed: Boolean,
        immutableEligible: Boolean
    ): List<Increment> {
        val container = resolveImmutableGetterTarget(accessorWord, suppressed, immutableEligible)
        if (container == null)
            return parser.scoreFunctionBody(
                functionName = null,
                isBlock = false,
                stopAtAccessor = true,
                suppressed = suppressed
            )
        parser.immutableGetterInspector.reset(container, parser.tokens)
        parser.tokens.extraTokenObserver = parser.immutableGetterInspector
        val increments = try {
            parser.scoreFunctionBody(
                functionName = null,
                isBlock = false,
                stopAtAccessor = true,
                suppressed = suppressed
            )
        } finally {
            parser.tokens.extraTokenObserver = null
        }
        if (parser.immutableGetterInspector.finish(parser.tokens)) {
            parser.collector.addStyle(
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
    private fun resolveImmutableGetterTarget(
        accessorWord: String,
        suppressed: Boolean,
        immutableEligible: Boolean
    ): ContainerValState? {
        if (accessorWord != "get" || !parser.styleOptions.enabled || !parser.styleOptions.immutableValGetter)
            return null
        if (suppressed || !immutableEligible || parser.containerStack.isEmpty())
            return null
        val container = parser.containerStack[parser.containerStack.lastIndex]
        if (container.isInterface || container.isSerializable)
            return null
        return container
    }
}
