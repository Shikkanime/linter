package devtools.linter.complexity

import devtools.linter.KDocViolation
import devtools.linter.kdoc.KDocBuffer

/**
 * Parses a `fun` declaration (or `fun interface`), checking KDoc, style, conventions, and complexity.
 *
 * @param scope Enclosing container names.
 * @param state Pending declaration state.
 * @param orderState Enclosing block ordering state.
 */
internal fun KotlinComplexityParser.parseMemberFunction(
    scope: List<String>,
    state: DeclarationState,
    orderState: BlockOrderState
) {
    val funLine = tokens.line
    val headerIndent = if (state.startIndent >= 0)
        state.startIndent
    else
        tokens.lineIndent
    tokens.advance()
    if (tokens.kind == TokenKind.KW_INTERFACE) {
        markDeclarationStartIfUnset(state)
        handleContainerDeclaration(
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
    val fnName = readFunctionNameBeforeParams()
    val fnNameBacktick = lastFunctionNameWasBacktick
    val fnHasTypeParams = lastFunctionHasTypeParams
    val needsKDocCheck = shouldValidateKDoc(state, fnName)
    val hasAttachedKDoc = needsKDocCheck &&
        tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true
    if (hasAttachedKDoc)
        functionKDocSnapshot.copyFrom(tokens.kdocBuffer)
    val hasForbiddenSee = hasForbiddenAttachedSee(needsKDocCheck, state)

    paramNamesScratch.clear()
    lastFunctionHasDefaultParam = false
    if (tokens.kind == TokenKind.LPAREN) {
        if (hasAttachedKDoc)
            readParameterNames(paramNamesScratch)
        else if (isTrackingInterfaceFunctions())
            readParameterNames(null)
        else
            skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
    }
    val fnHasDefaultParam = lastFunctionHasDefaultParam

    val qualifiedName = qualify(scope, fnName ?: "<anonymous>")
    inspectSignatureAfterParams(fnName)
    val bodyStart = signatureInfo.bodyStart
    val isUnitReturn = signatureInfo.isUnitReturn

    if (needsKDocCheck)
        validateFunctionKDoc(hasAttachedKDoc, qualifiedName, funLine, isUnitReturn)
    else if (hasForbiddenSee)
        collector.addKDoc(
            KDocViolation(displayPath, qualifiedName, funLine, KDocBuffer.FORBIDDEN_SEE_TAG)
        )

    checkFunctionConventionsAndStyle(scope, state, fnName, fnNameBacktick, qualifiedName, funLine)

    val hasBody = bodyStart == TokenKind.LBRACE || bodyStart == TokenKind.EQ
    recordInterfaceFunction(hasBody, fnHasTypeParams, fnHasDefaultParam)
    if (fnName != null && isRegisterableFunction(hasBody, fnName, state))
        registerDeclaredFunction(qualifiedName, fnName, funLine, state.visibility)

    scoreMemberFunctionBody(bodyStart, fnName, qualifiedName, funLine, headerIndent, state.suppressed)
}

/**
 * Checks whether a function skipped by full KDoc validation still carries a forbidden `@see` tag.
 *
 * @param needsKDocCheck True when full KDoc validation already runs on this function.
 * @param state Pending declaration state.
 * @return True when [KDocBuffer.FORBIDDEN_SEE_TAG] should be reported.
 */
internal fun KotlinComplexityParser.hasForbiddenAttachedSee(
    needsKDocCheck: Boolean,
    state: DeclarationState
): Boolean {
    val enabled = !needsKDocCheck && kdocOptions.enabled && kdocOptions.forbidSee
    if (!enabled || state.suppressed)
        return false
    return tokens.kdocBuffer?.isAttachedTo(state.startTokenIndex) == true &&
        tokens.kdocBuffer.hasSee
}

/**
 * Returns whether a parsed function with [fnName] should be registered for unused-function checks.
 *
 * @param hasBody True when the function defines `{ ... }` or `= ...`.
 * @param fnName Function simple identifier.
 * @param state Pending declaration state.
 * @return True when [fnName] is eligible for unused-function reporting.
 */
internal fun KotlinComplexityParser.isRegisterableFunction(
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
internal fun KotlinComplexityParser.inspectSignatureAfterParams(fnName: String?) {
    signatureInfo.hasExplicitReturnType = false
    var explicitUnit = false
    val hasColon = tokens.kind == TokenKind.COLON
    if (hasColon) {
        signatureInfo.hasExplicitReturnType = true
        tokens.advance()
        explicitUnit = checkPlainUnitReturnType()
    }
    val bodyStart = seekFunctionBodyStart(afterColon = hasColon && !explicitUnit)
    signatureInfo.bodyStart = bodyStart
    signatureInfo.isExplicitUnitReturn = explicitUnit
    val implicitBlockUnit = !signatureInfo.hasExplicitReturnType && bodyStart != TokenKind.EQ
    signatureInfo.isUnitReturn = explicitUnit || implicitBlockUnit || fnName == "main"
}

/**
 * Detects whether the return type starting after `:` is plain `Unit` (not `Unit?` or functional).
 *
 * @return True when the explicit return type is `Unit`.
 */
internal fun KotlinComplexityParser.checkPlainUnitReturnType(): Boolean {
    if (tokens.kind != TokenKind.IDENTIFIER || !tokens.textEquals("Unit"))
        return false
    tokens.advance()
    return tokens.kind != TokenKind.QUESTION &&
        tokens.kind != TokenKind.DOT &&
        tokens.kind != TokenKind.LT &&
        tokens.kind != TokenKind.ARROW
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
internal fun KotlinComplexityParser.checkFunctionConventionsAndStyle(
    scope: List<String>,
    state: DeclarationState,
    fnName: String?,
    fnNameBacktick: Boolean,
    qualifiedName: String,
    funLine: Int
) {
    if (isMissingExplicitReturnType(state)) {
        collector.addStyle(
            "explicit-return-type",
            funLine,
            "Function '$qualifiedName' must declare an explicit return type."
        )
    }
    if (isRedundantUnitReturnType(state.suppressed)) {
        collector.addStyle(
            "redundant-unit-return-type",
            funLine,
            "Function '$qualifiedName' must not declare an explicit ': Unit' return type; " +
                "omit it and use a block body if needed."
        )
    }
    checkTopLevelInternalConvention(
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
internal fun KotlinComplexityParser.isMissingExplicitReturnType(state: DeclarationState): Boolean {
    if (!styleOptions.enabled || !styleOptions.explicitReturnType || state.suppressed)
        return false
    if (state.hasAtTestAnnotation)
        return false
    return signatureInfo.bodyStart == TokenKind.EQ && !signatureInfo.hasExplicitReturnType
}

/**
 * Returns whether a function illegally declares an explicit `: Unit` return type.
 *
 * @param suppressed True when annotated with `@Suppress`.
 * @return True when `redundant-unit-return-type` violation should be emitted.
 */
internal fun KotlinComplexityParser.isRedundantUnitReturnType(suppressed: Boolean): Boolean {
    if (!styleOptions.enabled || !styleOptions.redundantUnitReturnType || suppressed)
        return false
    return signatureInfo.isExplicitUnitReturn
}

/**
 * Verifies backticked names, `@DisplayName`, and return types on JUnit test methods.
 *
 * @param state Pending declaration state.
 * @param fnNameBacktick True when the test method name used backticks.
 * @param qualifiedName Scope-qualified function name.
 * @param funLine One-based line number of the `fun` keyword.
 */
internal fun KotlinComplexityParser.checkTestMethodConventions(
    state: DeclarationState,
    fnNameBacktick: Boolean,
    qualifiedName: String,
    funLine: Int
) {
    if (!conventionOptions.enabled || !conventionOptions.isTestFile || state.suppressed)
        return
    if (!state.isTestMethodAnnotated)
        return
    if (conventionOptions.requireBacktickTestNames && !fnNameBacktick) {
        collector.addConvention(
            "test-backtick-name",
            funLine,
            "Test method '$qualifiedName' must use a backticked sentence name."
        )
    }
    if (conventionOptions.requireDisplayName && !state.hasDisplayName) {
        collector.addConvention(
            "test-display-name",
            funLine,
            "Test method '$qualifiedName' must be annotated with @DisplayName."
        )
    }
    if (shouldReportTestReturnType(state)) {
        collector.addConvention(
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
internal fun KotlinComplexityParser.shouldReportTestReturnType(state: DeclarationState): Boolean {
    if (!conventionOptions.forbidTestReturnType ||
        !state.hasAtTestAnnotation ||
        !signatureInfo.hasExplicitReturnType
    )
        return false
    return !signatureInfo.isExplicitUnitReturn ||
        !styleOptions.enabled ||
        !styleOptions.redundantUnitReturnType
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
internal fun KotlinComplexityParser.scoreMemberFunctionBody(
    bodyStart: TokenKind,
    fnName: String?,
    qualifiedName: String,
    funLine: Int,
    headerIndent: Int,
    suppressed: Boolean
) {
    val increments = when (bodyStart) {
        TokenKind.LBRACE -> scoreFunctionBody(
            functionName = fnName,
            isBlock = true,
            suppressed = suppressed,
            baseIndent = minOf(headerIndent, tokens.lineIndent)
        )
        TokenKind.EQ -> {
            val eqLine = tokens.line
            tokens.advance()
            if (isExpressionBodySameLineViolation(eqLine, suppressed)) {
                collector.addStyle(
                    "expression-body-newline",
                    eqLine,
                    "Expression body of '$qualifiedName' must start on the line following '='."
                )
            }
            scoreFunctionBody(fnName, isBlock = false, suppressed = suppressed)
        }
        else -> return
    }
    if (scoreComplexity)
        recordQualifiedReport(qualifiedName, funLine, increments)
}

/**
 * Checks whether an expression body starts on the same line as `=`.
 *
 * @param eqLine One-based line number of `=`.
 * @param suppressed True when annotated with `@Suppress`.
 * @return True when an `expression-body-newline` violation applies.
 */
internal fun KotlinComplexityParser.isExpressionBodySameLineViolation(
    eqLine: Int,
    suppressed: Boolean
): Boolean {
    if (!styleOptions.enabled || !styleOptions.expressionBodyNewLine || suppressed)
        return false
    return tokens.kind != TokenKind.EOF && tokens.line == eqLine
}

/**
 * Validates attached KDoc completeness for a function against [kdocOptions].
 *
 * @param hasAttachedKDoc True when a KDoc block directly precedes the declaration.
 * @param qualifiedName Scope-qualified function name.
 * @param funLine One-based line number of the `fun` keyword.
 * @param isUnitReturn True when the function returns `Unit`.
 */
internal fun KotlinComplexityParser.validateFunctionKDoc(
    hasAttachedKDoc: Boolean,
    qualifiedName: String,
    funLine: Int,
    isUnitReturn: Boolean
) {
    if (!hasAttachedKDoc) {
        collector.addKDoc(KDocViolation(displayPath, qualifiedName, funLine, KDocBuffer.MISSING_KDOC))
        return
    }
    val violation = functionKDocSnapshot.validate(
        path = displayPath,
        qualifiedName = qualifiedName,
        line = funLine,
        parameterNames = paramNamesScratch,
        options = kdocOptions,
        isUnitReturn = isUnitReturn
    )
    if (violation != null)
        collector.addKDoc(violation)
}

/**
 * Determines whether KDoc completeness checks apply to a function declaration.
 *
 * @param state Pending declaration state.
 * @param fnName Simple function name, or null.
 * @return True when the function must carry complete KDoc.
 */
internal fun KotlinComplexityParser.shouldValidateKDoc(state: DeclarationState, fnName: String?): Boolean {
    if (!kdocOptions.enabled || fnName == null)
        return false
    if (state.isOverride || state.isTestAnnotated || state.suppressed)
        return false
    if (state.visibility == "private" && !kdocOptions.includePrivate)
        return false
    return true
}
