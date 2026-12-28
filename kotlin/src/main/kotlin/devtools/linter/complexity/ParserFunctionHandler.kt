package devtools.linter.complexity
import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer

internal class ParserFunctionHandler(private val parser: KotlinComplexityParser) {
    /**
     * Parses a `fun` declaration (or `fun interface`), checking KDoc, style, conventions, and complexity.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     * @param orderState Enclosing block ordering state.
     */
    fun parseMemberFunction(
        scope: List<String>,
        state: DeclarationState,
        orderState: BlockOrderState
    ) {
        val funLine = parser.tokens.line
        val headerIndent = if (state.startIndent >= 0)
            state.startIndent
        else
            parser.tokens.lineIndent
        parser.tokens.advance()
        if (parser.tokens.kind == TokenKind.KW_INTERFACE) {
            parser.markDeclarationStartIfUnset(state)
            parser.containerHandler.handleContainerDeclaration(
            scope = scope,
            state = state,
            orderState = orderState,
            overrideLine = funLine,
            isFunInterface = true
        )
            return
        }

        orderState.seenNonConstantMember = true
        orderState.seenNonNestedMember = true
        val fnName = parser.functionSignature.readFunctionNameBeforeParams()
        val fnNameBacktick = parser.lastFunctionNameWasBacktick
        val fnHasTypeParams = parser.lastFunctionHasTypeParams
        val extReceiverSimple = parser.lastExtensionReceiverSimple
        val extReceiverQualified = parser.lastExtensionReceiverQualified
        val needsKDocCheck = shouldValidateKDoc(state, fnName)
        val hasAttachedKDoc = needsKDocCheck &&
            parser.tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true
        if (hasAttachedKDoc)
            parser.functionKDocSnapshot.copyFrom(parser.tokens.kdocBuffer)
        val hasForbiddenSee = hasForbiddenAttachedSee(needsKDocCheck, state)

        parser.paramNamesScratch.clear()
        parser.lastFunctionHasDefaultParam = false
        if (parser.tokens.kind == TokenKind.LPAREN) {
            if (hasAttachedKDoc)
                parser.functionSignature.readParameterNames(parser.paramNamesScratch)
            else if (parser.containerHandler.isTrackingInterfaceFunctions())
                parser.functionSignature.readParameterNames(null)
            else
                parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        }
        val fnHasDefaultParam = parser.lastFunctionHasDefaultParam

        val qualifiedName = parser.qualify(scope, fnName ?: "<anonymous>")
        inspectSignatureAfterParams(fnName)
        val bodyStart = parser.signatureInfo.bodyStart
        val isUnitReturn = parser.signatureInfo.isUnitReturn

        if (needsKDocCheck)
            validateFunctionKDoc(hasAttachedKDoc, qualifiedName, funLine, isUnitReturn)
        else if (hasForbiddenSee)
            parser.collector.addKDoc(
                KDocViolation(parser.displayPath, qualifiedName, funLine, KDocBuffer.FORBIDDEN_SEE_TAG)
            )

        checkFunctionConventionsAndStyle(scope, state, fnName, fnNameBacktick, qualifiedName, funLine)

        val hasBody = bodyStart == TokenKind.LBRACE || bodyStart == TokenKind.EQ
        parser.containerHandler.recordInterfaceFunction(hasBody, fnHasTypeParams, fnHasDefaultParam)
        recordExtensionFunctionIfEligible(
            state = state,
            hasBody = hasBody,
            fnName = fnName,
            funLine = funLine,
            receiverSimple = extReceiverSimple,
            receiverQualified = extReceiverQualified
        )
        if (fnName != null && isRegisterableFunction(hasBody, fnName, state))
            parser.functionSignature.registerDeclaredFunction(qualifiedName, fnName, funLine, state.visibility)

        scoreMemberFunctionBody(bodyStart, fnName, qualifiedName, funLine, headerIndent, state.suppressed)
    }

    /**
     * Records an extension function declaration when eligible for `same-module-extension` checks.
     *
     * @param state Pending declaration modifiers and suppression flag.
     * @param hasBody True when the function defines `{ ... }` or `= ...`.
     * @param fnName Function simple identifier, or null for anonymous functions.
     * @param funLine One-based line number of the `fun` keyword.
     * @param receiverSimple Simple name of the captured receiver type, or null if not eligible.
     * @param receiverQualified Qualified name of the captured receiver type, or null if not eligible.
     */
    private fun recordExtensionFunctionIfEligible(
        state: DeclarationState,
        hasBody: Boolean,
        fnName: String?,
        funLine: Int,
        receiverSimple: String?,
        receiverQualified: String?
    ) {
        if (!parser.styleOptions.enabled || !parser.styleOptions.sameModuleExtension)
            return
        if (state.suppressed || state.isOverride || !hasBody)
            return
        if (fnName == null || receiverSimple == null || receiverQualified == null)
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
                memberName = fnName,
                line = funLine
            )
        )
    }

    /**
     * Checks whether a function skipped by full KDoc validation still carries a forbidden `@see` tag.
     *
     * @param needsKDocCheck True when full KDoc validation already runs on this function.
     * @param state Pending declaration state.
     * @return True when [KDocBuffer.FORBIDDEN_SEE_TAG] should be reported.
     */
    private fun hasForbiddenAttachedSee(
        needsKDocCheck: Boolean,
        state: DeclarationState
    ): Boolean {
        val enabled = !needsKDocCheck && parser.kdocOptions.enabled && parser.kdocOptions.forbidSee
        if (!enabled || state.suppressed)
            return false
        return parser.tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true &&
            parser.tokens.kdocBuffer.hasSee
    }

    /**
     * Returns whether a parsed function with [fnName] should be registered for unused-function checks.
     *
     * @param hasBody True when the function defines `{ ... }` or `= ...`.
     * @param fnName Function simple identifier.
     * @param state Pending declaration state.
     * @return True when [fnName] is eligible for unused-function reporting.
     */
    private fun isRegisterableFunction(
        hasBody: Boolean,
        fnName: String,
        state: DeclarationState
    ): Boolean =
        hasBody && !state.excludedFromUnused && fnName != "main"

    /**
     * Reads optional return type metadata and locates the start of the function body.
     *
     * @param fnName Function simple identifier (used to detect `main`).
     */
    private fun inspectSignatureAfterParams(fnName: String?) {
        parser.signatureInfo.hasExplicitReturnType = false
        var explicitUnit = false
        val hasColon = parser.tokens.kind == TokenKind.COLON
        if (hasColon) {
            parser.signatureInfo.hasExplicitReturnType = true
            parser.tokens.advance()
            explicitUnit = checkPlainUnitReturnType()
        }
        val bodyStart = parser.functionSignature.seekFunctionBodyStart(afterColon = hasColon && !explicitUnit)
        parser.signatureInfo.bodyStart = bodyStart
        parser.signatureInfo.isExplicitUnitReturn = explicitUnit
        val implicitBlockUnit = !parser.signatureInfo.hasExplicitReturnType && bodyStart != TokenKind.EQ
        parser.signatureInfo.isUnitReturn = explicitUnit || implicitBlockUnit || fnName == "main"
    }

    /**
     * Detects whether the return type starting after `:` is plain `Unit` (not `Unit?` or functional).
     *
     * @return True when the explicit return type is `Unit`.
     */
    private fun checkPlainUnitReturnType(): Boolean {
        if (parser.tokens.kind != TokenKind.IDENTIFIER || !parser.tokens.textEquals("Unit"))
            return false
        parser.tokens.advance()
        return parser.tokens.kind != TokenKind.QUESTION &&
            parser.tokens.kind != TokenKind.DOT &&
            parser.tokens.kind != TokenKind.LT &&
            parser.tokens.kind != TokenKind.ARROW
    }

    /**
     * Evaluates explicit return type, top-level internal visibility, and JUnit test conventions.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     * @param fnName Simple function name, or null.
     * @param fnNameBacktick True if [fnName] was backtick-quoted.
     * @param qualifiedName Scope-qualified function name.
     * @param funLine One-based line number of the `fun` keyword.
     */
    private fun checkFunctionConventionsAndStyle(
        scope: List<String>,
        state: DeclarationState,
        fnName: String?,
        fnNameBacktick: Boolean,
        qualifiedName: String,
        funLine: Int
    ) {
        if (isMissingExplicitReturnType(state)) {
            parser.collector.addStyle(
                "explicit-return-type",
                funLine,
                "Function '$qualifiedName' must declare an explicit return type."
            )
        }
        if (isRedundantUnitReturnType(state.suppressed)) {
            parser.collector.addStyle(
                "redundant-unit-return-type",
                funLine,
                "Function '$qualifiedName' must not declare an explicit ': Unit' return type; " +
                    "omit it and use a block body if needed."
            )
        }
        parser.propertyHandler.checkTopLevelInternalConvention(
            scope = scope,
            visibility = state.visibility,
            suppressed = state.suppressed,
            name = fnName ?: "<anonymous>",
            line = funLine
        )
        checkTestMethodConventions(state, fnNameBacktick, qualifiedName, funLine)
    }

    /**
     * Returns whether an expression-body function illegally omits an explicit return type.
     *
     * @param state Pending declaration state.
     * @return True when `explicit-return-type` violation should be emitted.
     */
    private fun isMissingExplicitReturnType(state: DeclarationState): Boolean {
        if (!parser.styleOptions.enabled || !parser.styleOptions.explicitReturnType || state.suppressed)
            return false
        if (state.hasAtTestAnnotation)
            return false
        return parser.signatureInfo.bodyStart == TokenKind.EQ && !parser.signatureInfo.hasExplicitReturnType
    }

    /**
     * Returns whether a function illegally declares an explicit `: Unit` return type.
     *
     * @param suppressed True when annotated with `@Suppress`.
     * @return True when `redundant-unit-return-type` violation should be emitted.
     */
    private fun isRedundantUnitReturnType(suppressed: Boolean): Boolean {
        if (!parser.styleOptions.enabled || !parser.styleOptions.redundantUnitReturnType || suppressed)
            return false
        return parser.signatureInfo.isExplicitUnitReturn
    }

    /**
     * Verifies backticked names, `@DisplayName`, and return types on JUnit test methods.
     *
     * @param state Pending declaration state.
     * @param fnNameBacktick True when the test method name used backticks.
     * @param qualifiedName Scope-qualified function name.
     * @param funLine One-based line number of the `fun` keyword.
     */
    private fun checkTestMethodConventions(
        state: DeclarationState,
        fnNameBacktick: Boolean,
        qualifiedName: String,
        funLine: Int
    ) {
        if (!parser.conventionOptions.enabled || !parser.conventionOptions.isTestFile || state.suppressed)
            return
        if (!state.isTestMethodAnnotated)
            return
        if (parser.conventionOptions.requireBacktickTestNames && !fnNameBacktick) {
            parser.collector.addConvention(
                "test-backtick-name",
                funLine,
                "Test method '$qualifiedName' must use a backticked sentence name."
            )
        }
        if (parser.conventionOptions.requireDisplayName && !state.hasDisplayName) {
            parser.collector.addConvention(
                "test-display-name",
                funLine,
                "Test method '$qualifiedName' must be annotated with @DisplayName."
            )
        }
        if (shouldReportTestReturnType(state)) {
            parser.collector.addConvention(
                "test-return-type",
                funLine,
                "Test method '$qualifiedName' annotated with @Test must not declare a return type."
            )
        }
    }

    /**
     * Returns whether a `@Test` method illegally declares a return type under conventions.
     *
     * Avoids duplicating `redundant-unit-return-type` when the style check already reports `: Unit`.
     *
     * @param state Pending declaration state.
     * @return True when `test-return-type` violation should be emitted.
     */
    private fun shouldReportTestReturnType(state: DeclarationState): Boolean {
        if (!parser.conventionOptions.forbidTestReturnType ||
            !state.hasAtTestAnnotation ||
            !parser.signatureInfo.hasExplicitReturnType
        )
            return false
        return !parser.signatureInfo.isExplicitUnitReturn ||
            !parser.styleOptions.enabled ||
            !parser.styleOptions.redundantUnitReturnType
    }

    /**
     * Checks expression-body newline placement and scores the body of a function declaration.
     *
     * @param bodyStart Opening token kind (`{`, `=`, or `EOF` for bodyless contracts).
     * @param fnName Function simple identifier for recursion checks.
     * @param qualifiedName Scope-qualified function name.
     * @param funLine One-based line number of the `fun` keyword.
     * @param headerIndent Leading indentation of the declaration header.
     * @param suppressed True when annotated with `@Suppress`.
     */
    private fun scoreMemberFunctionBody(
        bodyStart: TokenKind,
        fnName: String?,
        qualifiedName: String,
        funLine: Int,
        headerIndent: Int,
        suppressed: Boolean
    ) {
        val increments = when (bodyStart) {
            TokenKind.LBRACE -> parser.scoreFunctionBody(
                functionName = fnName,
                isBlock = true,
                suppressed = suppressed,
                baseIndent = minOf(headerIndent, parser.tokens.lineIndent)
            )
            TokenKind.EQ -> {
                val eqLine = parser.tokens.line
                parser.tokens.advance()
                if (isExpressionBodySameLineViolation(eqLine, suppressed)) {
                    parser.collector.addStyle(
                        "expression-body-newline",
                        eqLine,
                        "Expression body of '$qualifiedName' must start on the line following '='."
                    )
                }
                parser.scoreFunctionBody(fnName, isBlock = false, suppressed = suppressed)
            }
            else -> return
        }
        if (parser.scoreComplexity)
            parser.recordQualifiedReport(qualifiedName, funLine, increments)
    }

    /**
     * Checks whether an expression body starts on the same line as `=`.
     *
     * @param eqLine One-based line number of `=`.
     * @param suppressed True when annotated with `@Suppress`.
     * @return True when an `expression-body-newline` violation applies.
     */
    fun isExpressionBodySameLineViolation(
        eqLine: Int,
        suppressed: Boolean
    ): Boolean {
        if (!parser.styleOptions.enabled || !parser.styleOptions.expressionBodyNewLine || suppressed)
            return false
        return parser.tokens.kind != TokenKind.EOF && parser.tokens.line == eqLine
    }

    /**
     * Validates attached KDoc completeness for a function against [kdocOptions].
     *
     * @param hasAttachedKDoc True when a KDoc block directly precedes the declaration.
     * @param qualifiedName Scope-qualified function name.
     * @param funLine One-based line number of the `fun` keyword.
     * @param isUnitReturn True when the function returns `Unit`.
     */
    private fun validateFunctionKDoc(
        hasAttachedKDoc: Boolean,
        qualifiedName: String,
        funLine: Int,
        isUnitReturn: Boolean
    ) {
        if (!hasAttachedKDoc) {
            parser.collector.addKDoc(KDocViolation(parser.displayPath, qualifiedName, funLine, KDocBuffer.MISSING_KDOC))
            return
        }
        val violation = parser.functionKDocSnapshot.validate(
            path = parser.displayPath,
            qualifiedName = qualifiedName,
            line = funLine,
            parameterNames = parser.paramNamesScratch,
            options = parser.kdocOptions,
            isUnitReturn = isUnitReturn
        )
        if (violation != null)
            parser.collector.addKDoc(violation)
    }

    /**
     * Determines whether KDoc completeness checks apply to a function declaration.
     *
     * @param state Pending declaration state.
     * @param fnName Simple function name, or null.
     * @return True when the function must carry complete KDoc.
     */
    private fun shouldValidateKDoc(state: DeclarationState, fnName: String?): Boolean {
        if (!parser.kdocOptions.enabled || fnName == null)
            return false
        if (state.isOverride || state.isTestAnnotated || state.suppressed)
            return false
        if (state.visibility == "private" && !parser.kdocOptions.includePrivate)
            return false
        return true
    }

    /**
     * Parses a secondary `constructor` delegation header and body block.
     *
     * @param scope Enclosing class scope.
     * @param suppressed True when `@Suppress` applies to the constructor.
     */
    fun parseSecondaryConstructor(scope: List<String>, suppressed: Boolean) {
        val ctorLine = parser.tokens.line
        val ctorIndent = parser.tokens.lineIndent
        parser.tokens.advance()
        if (parser.tokens.kind == TokenKind.LPAREN)
            parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)

        if (parser.tokens.kind == TokenKind.COLON) {
            parser.tokens.advance()
            while (parser.tokens.kind != TokenKind.EOF && parser.tokens.kind != TokenKind.LBRACE) {
                if (parser.tokens.kind == TokenKind.LPAREN)
                    parser.headerAndAnnotations.skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
                else if (parser.tokens.hadNewlineBefore || parser.tokens.kind == TokenKind.RBRACE)
                    return
                else
                    parser.tokens.advance()
            }
        }

        if (parser.tokens.kind == TokenKind.LBRACE) {
            val increments = parser.scoreFunctionBody(
                functionName = null,
                isBlock = true,
                suppressed = suppressed,
                baseIndent = minOf(ctorIndent, parser.tokens.lineIndent)
            )
            if (parser.scoreComplexity)
                parser.recordReport(scope, "<init>", ctorLine, increments)
        }
    }

    /**
     * Parses a class `init { ... }` block and records its cognitive complexity report.
     *
     * @param scope Enclosing class scope.
     * @param suppressed True when `@Suppress` applies to the initializer.
     */
    fun parseClassInitializer(scope: List<String>, suppressed: Boolean) {
        val initLine = parser.tokens.line
        val initIndent = parser.tokens.lineIndent
        parser.tokens.advance()
        if (parser.tokens.kind == TokenKind.LBRACE) {
            val increments = parser.scoreFunctionBody(
                functionName = null,
                isBlock = true,
                suppressed = suppressed,
                baseIndent = minOf(initIndent, parser.tokens.lineIndent)
            )
            if (parser.scoreComplexity)
                parser.recordReport(scope, "init", initLine, increments)
        }
    }

    /**
     * Skips a `typealias` declaration and its aliased type reference.
     */
    fun skipTypeAlias() {
        parser.tokens.advance()
        while (parser.tokens.kind != TokenKind.EOF && parser.tokens.kind != TokenKind.EQ)
            parser.tokens.advance()
        if (parser.tokens.kind == TokenKind.EQ) {
            parser.tokens.advance()
            parser.propertyHandler.skipTypeReference()
        }
    }
}
