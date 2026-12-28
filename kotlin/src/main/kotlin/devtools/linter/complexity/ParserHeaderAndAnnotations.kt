package devtools.linter.complexity

/**
 * Consumes a `package` header while disabling identifier usage and pattern tracking.
 */
internal fun KotlinComplexityParser.parsePackageHeader() {
    hasPackageDeclaration = true
    tokens.recordIdentifierUsage = false
    try {
        tokens.advance()
        while (tokens.kind == TokenKind.IDENTIFIER || tokens.kind == TokenKind.DOT) {
            if (tokens.hadNewlineBefore)
                break
            tokens.advance()
        }
        if (tokens.kind == TokenKind.SEMICOLON)
            tokens.advance()
    } finally {
        tokens.recordIdentifierUsage = true
    }
}

/**
 * Consumes an `import` directive and registers non-wildcard, non-operator imports.
 */
internal fun KotlinComplexityParser.parseImportHeader() {
    val importLine = tokens.line
    tokens.recordIdentifierUsage = false
    try {
        tokens.advance()
        val parsed = readImportPathAndName()
        if (parsed != null && importTracker != null)
            importTracker.addImport(importLine, parsed.first, parsed.second)
        if (tokens.kind == TokenKind.SEMICOLON)
            tokens.advance()
    } finally {
        tokens.recordIdentifierUsage = true
    }
}

/**
 * Reads the dot-separated import path and effective simple name (or alias) from an `import`.
 *
 * @return Pair of full import path and effective simple identifier, or null for wildcards/operators.
 */
internal fun KotlinComplexityParser.readImportPathAndName(): Pair<String, String>? {
    val pathBuilder = StringBuilder()
    var lastSegment = ""

    while (tokens.kind != TokenKind.EOF && !tokens.hadNewlineBefore) {
        when (tokens.kind) {
            TokenKind.SEMICOLON, TokenKind.KW_AS -> break
            TokenKind.DOT -> {
                pathBuilder.append('.')
                tokens.advance()
            }
            TokenKind.OPERATOR -> {
                tokens.advance()
                return null
            }
            else -> {
                if (!isImportNameToken(tokens.kind))
                    break
                lastSegment = tokens.text
                pathBuilder.append(lastSegment)
                tokens.advance()
            }
        }
    }

    if (lastSegment.isEmpty())
        return null

    val alias = readOptionalImportAlias(pathBuilder)
    return pathBuilder.toString() to (alias ?: lastSegment)
}

/**
 * Returns whether [kind] is valid as a segment inside an import path.
 *
 * @param kind Current [TokenKind].
 * @return True for identifiers or soft keywords.
 */
internal fun KotlinComplexityParser.isImportNameToken(kind: TokenKind): Boolean =
    kind == TokenKind.IDENTIFIER || isSoftKeywordToken(kind)

/**
 * Reads an optional `as Alias` suffix at the end of an import statement.
 *
 * @param pathBuilder Buffer holding the base import path.
 * @return Alias identifier if present, or null otherwise.
 */
internal fun KotlinComplexityParser.readOptionalImportAlias(pathBuilder: StringBuilder): String? {
    if (tokens.kind != TokenKind.KW_AS || tokens.hadNewlineBefore)
        return null
    tokens.advance()
    if (tokens.kind != TokenKind.IDENTIFIER || tokens.hadNewlineBefore)
        return null
    val alias = tokens.text
    pathBuilder.append(" as ")
        .append(alias)
    tokens.advance()
    return alias
}

/**
 * Returns whether [kind] is a soft keyword allowed inside qualified names and declarations.
 *
 * @param kind Token classification to test.
 * @return True when [kind] is a soft Kotlin keyword.
 */
internal fun KotlinComplexityParser.isSoftKeywordToken(kind: TokenKind): Boolean =
    when (kind) {
        TokenKind.KW_INIT,
        TokenKind.KW_ENUM,
        TokenKind.KW_COMPANION,
        TokenKind.KW_CONSTRUCTOR,
        TokenKind.KW_WHERE,
        TokenKind.KW_BY -> true
        else -> false
    }

/**
 * Dispatches declaration-level identifiers as property accessors (`get`/`set`) or modifiers.
 *
 * @param scope Enclosing container names.
 * @param state Pending declaration state.
 */
internal fun KotlinComplexityParser.stepDeclarationIdentifier(scope: List<String>, state: DeclarationState) {
    val propertyName = state.lastPropertyName
    if (propertyName != null && isPropertyAccessorToken()) {
        val accessorStartLine = if (state.startLine > 0)
            state.startLine
        else
            tokens.line
        val accessorIndent = if (state.startIndent >= 0)
            state.startIndent
        else
            tokens.lineIndent
        if (isAccessorSameLineViolation(accessorStartLine, state)) {
            collector.addStyle(
                "accessor-newline",
                accessorStartLine,
                "Property accessor '${tokens.text}' for '$propertyName' must be placed on a new line."
            )
        }
        parsePropertyAccessor(
            scope = scope,
            propName = propertyName,
            suppressed = state.suppressed || state.lastPropertySuppressed,
            immutableEligible = state.lastPropertyIsImmutableEligible,
            accessorIndent = accessorIndent
        )
        state.lastPropertyEndLine = tokens.previousLine
        state.lastPropertyIsImmutableEligible = false
        state.lastPropertySuppressed = false
        resetNonPropertyDeclarationState(state)
        return
    }
    applyModifierIfPresent(state)
    tokens.advance()
}

/**
 * Checks whether a property accessor starts on the same line the property ended on.
 *
 * @param accessorStartLine Starting line of the accessor (including its modifiers/annotations).
 * @param state Pending declaration state holding [DeclarationState.lastPropertyEndLine].
 * @return True when an `accessor-newline` style violation applies.
 */
internal fun KotlinComplexityParser.isAccessorSameLineViolation(
    accessorStartLine: Int,
    state: DeclarationState
): Boolean {
    if (!styleOptions.enabled || !styleOptions.accessorNewLine || state.suppressed)
        return false
    return accessorStartLine == state.lastPropertyEndLine
}

/**
 * Updates [state] if the current identifier is a Kotlin declaration modifier word.
 *
 * @param state Pending declaration state.
 */
internal fun KotlinComplexityParser.applyModifierIfPresent(state: DeclarationState) {
    if (!isModifierWord(tokens.text)) {
        state.lastPropertyName = null
        state.lastPropertyEndLine = -1
        state.startTokenIndex = -1
        state.startLine = -1
        return
    }
    markDeclarationStartIfUnset(state)
    when {
        tokens.textEquals("private") -> state.visibility = "private"
        tokens.textEquals("internal") -> state.visibility = "internal"
        tokens.textEquals("protected") -> state.visibility = "protected"
        tokens.textEquals("public") -> state.visibility = "public"
        tokens.textEquals("const") -> state.isConst = true
        tokens.textEquals("override") -> {
            state.isOverride = true
            state.excludedFromUnused = true
        }
        tokens.textEquals("open") ||
            tokens.textEquals("abstract") -> state.isOpenOrAbstract = true
        tokens.textEquals("sealed") -> state.isSealedOrExternal = true
        isExclusionModifier() -> {
            state.excludedFromUnused = true
            if (tokens.textEquals("external"))
                state.isSealedOrExternal = true
        }
    }
}

/**
 * Returns whether the current modifier token excludes a function from unused-function reporting.
 *
 * @return True for `operator`, `abstract`, `expect`, `actual`, or `external`.
 */
internal fun KotlinComplexityParser.isExclusionModifier(): Boolean =
    tokens.textEquals("operator") ||
        tokens.textEquals("abstract") ||
        tokens.textEquals("expect") ||
        tokens.textEquals("actual") ||
        tokens.textEquals("external")

/**
 * Resets all pending declaration metadata including the trailing property accessor context.
 *
 * @param state Pending declaration state.
 */
internal fun KotlinComplexityParser.resetDeclarationState(state: DeclarationState) {
    state.lastPropertyName = null
    state.lastPropertyEndLine = -1
    state.lastPropertyIsImmutableEligible = false
    state.lastPropertySuppressed = false
    resetNonPropertyDeclarationState(state)
}

/**
 * Resets modifier and annotation state while keeping trailing property accessor context intact.
 *
 * @param state Pending declaration state.
 */
internal fun KotlinComplexityParser.resetNonPropertyDeclarationState(state: DeclarationState) {
    state.startTokenIndex = -1
    state.startLine = -1
    state.startIndent = -1
    state.pendingCompanion = false
    state.pendingEnum = false
    state.visibility = "public"
    state.isOverride = false
    state.isOpenOrAbstract = false
    state.isSealedOrExternal = false
    state.isConst = false
    state.isTestAnnotated = false
    state.isTestMethodAnnotated = false
    state.hasAtTestAnnotation = false
    state.isNestedTestAnnotated = false
    state.hasDisplayName = false
    state.hasSerializableAnnotation = false
    state.hasMockKExtension = false
    state.hasMockKPropertyAnnotation = false
    state.suppressed = false
    state.excludedFromUnused = false
}

/**
 * Returns whether the current identifier is `get` or `set`.
 *
 * @return True for `get` or `set`.
 */
internal fun KotlinComplexityParser.isPropertyAccessorToken(): Boolean =
    tokens.text == "get" || tokens.text == "set"

/**
 * Returns whether [word] belongs to the set of recognized Kotlin declaration modifiers.
 *
 * @param word Identifier text to check.
 * @return True when [word] is a declaration modifier.
 */
internal fun KotlinComplexityParser.isModifierWord(word: String): Boolean =
    word in KotlinComplexityParser.MODIFIER_WORDS

/**
 * Consumes an annotation on an enum entry or constructor parameter and reports `@Suppress`.
 *
 * @return True when the skipped annotation was `@Suppress`.
 */
internal fun KotlinComplexityParser.skipAnnotationAndCaptureSuppress(): Boolean {
    tokens.advance()
    if (tokens.kind == TokenKind.LBRACKET) {
        skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
        return false
    }
    val annotationName = readAnnotationName(isTopLevel = false) ?: return false
    if (tokens.kind == TokenKind.LT)
        skipAngleBrackets()
    if (tokens.kind == TokenKind.LPAREN)
        skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
    return annotationName == "Suppress"
}

/**
 * Consumes an `@Annotation` (or `@[...]` use-site group) and records state on [state].
 *
 * @param state Optional declaration state updated with test, MockK, or suppress flags.
 * @param isTopLevel True at file top level so pre-import annotation identifiers are tracked.
 */
internal fun KotlinComplexityParser.skipAnnotation(
    state: DeclarationState? = null,
    isTopLevel: Boolean = false
) {
    tokens.advance()
    if (tokens.kind == TokenKind.LBRACKET) {
        skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
        return
    }
    val annotationName = readAnnotationName(isTopLevel) ?: return
    applyAnnotationState(annotationName, state)
    if (tokens.kind == TokenKind.LT)
        skipAngleBrackets()
    if (tokens.kind == TokenKind.LPAREN)
        skipAnnotationArguments(annotationName, state, isTopLevel)
}

/**
 * Records entrypoint, JUnit test, `@Nested`, `@DisplayName`, and `@MockK` annotation flags.
 *
 * @param annotationName Simple name of the parsed annotation.
 * @param state Target declaration state, or null when skipping nested annotations.
 */
internal fun KotlinComplexityParser.applyAnnotationState(annotationName: String, state: DeclarationState?) {
    if (state == null)
        return
    if (annotationName in KotlinComplexityParser.ENTRYPOINT_ANNOTATIONS)
        state.excludedFromUnused = true
    if (annotationName in KotlinComplexityParser.TEST_ANNOTATIONS)
        state.isTestAnnotated = true
    if (annotationName in KotlinComplexityParser.TEST_METHOD_ANNOTATIONS)
        state.isTestMethodAnnotated = true
    if (annotationName == "Test")
        state.hasAtTestAnnotation = true
    if (annotationName == "Nested")
        state.isNestedTestAnnotated = true
    if (annotationName == "DisplayName")
        state.hasDisplayName = true
    if (annotationName == "Serializable")
        state.hasSerializableAnnotation = true
    if (annotationName in KotlinComplexityParser.MOCKK_PROPERTY_ANNOTATIONS)
        state.hasMockKPropertyAnnotation = true
}

/**
 * Reads a qualified or use-site targeted annotation name and returns its final segment.
 *
 * @param isTopLevel True at file top level to record identifiers before `import` headers.
 * @return Simple annotation name, or null for bracketed `@use:[...]` lists.
 */
internal fun KotlinComplexityParser.readAnnotationName(isTopLevel: Boolean): String? {
    var name = consumeAnnotationSegment(isTopLevel)
    while (tokens.kind == TokenKind.DOT || tokens.kind == TokenKind.COLON) {
        tokens.advance()
        if (tokens.kind == TokenKind.LBRACKET) {
            skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
            return null
        }
        val next = consumeAnnotationSegment(isTopLevel)
        if (next.isNotEmpty())
            name = next
    }
    return name
}

/**
 * Consumes one identifier segment of an annotation name and optionally records it pre-import.
 *
 * @param isTopLevel True at file top level.
 * @return Identifier text, or empty string if the current token is not an identifier.
 */
internal fun KotlinComplexityParser.consumeAnnotationSegment(isTopLevel: Boolean): String {
    if (tokens.kind != TokenKind.IDENTIFIER)
        return ""
    val segment = tokens.text
    if (isTopLevel && importTracker != null)
        addPreImportIdentifier(segment)
    tokens.advance()
    return segment
}

/**
 * Skips `( ... )` arguments of an annotation while inspecting `@Suppress` and `@ExtendWith`.
 *
 * @param annotationName Simple annotation name.
 * @param state Optional pending declaration state.
 * @param isTopLevel True at file top level.
 */
internal fun KotlinComplexityParser.skipAnnotationArguments(
    annotationName: String,
    state: DeclarationState?,
    isTopLevel: Boolean
) {
    if (annotationName == "Suppress" && state != null) {
        state.excludedFromUnused = true
        state.suppressed = true
    }
    val trackPreImport = isTopLevel && importTracker != null
    val trackExtendWith = annotationName == "ExtendWith" && state != null
    if (!trackPreImport && !trackExtendWith) {
        skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        return
    }
    scanAnnotationArgumentTokens(state, trackPreImport, trackExtendWith)
}

/**
 * Scans tokens inside an annotation argument list to capture pre-import or `MockKExtension` refs.
 *
 * @param state Optional pending declaration state.
 * @param trackPreImport True when identifiers should be saved for deferred import usage.
 * @param trackExtendWith True when checking `@ExtendWith(...)` for `MockKExtension`.
 */
internal fun KotlinComplexityParser.scanAnnotationArgumentTokens(
    state: DeclarationState?,
    trackPreImport: Boolean,
    trackExtendWith: Boolean
) {
    tokens.advance()
    var depth = 1
    while (tokens.kind != TokenKind.EOF && depth > 0) {
        when (tokens.kind) {
            TokenKind.LPAREN -> depth++
            TokenKind.RPAREN -> depth--
            TokenKind.IDENTIFIER ->
                handleAnnotationArgumentIdentifier(state, trackPreImport, trackExtendWith)
            else -> {}
        }
        tokens.advance()
    }
}

/**
 * Processes an identifier inside annotation arguments for import usage and `MockKExtension`.
 *
 * @param state Optional pending declaration state.
 * @param trackPreImport True when recording pre-import identifiers.
 * @param trackExtendWith True when checking for `MockKExtension`.
 */
internal fun KotlinComplexityParser.handleAnnotationArgumentIdentifier(
    state: DeclarationState?,
    trackPreImport: Boolean,
    trackExtendWith: Boolean
) {
    if (trackPreImport)
        addPreImportIdentifier(tokens.text)
    if (trackExtendWith && tokens.textEquals("MockKExtension"))
        state?.hasMockKExtension = true
}

/**
 * Skips a balanced delimited block from [open] to [close], recording callable references.
 *
 * @param open Opening delimiter [TokenKind].
 * @param close Matching closing delimiter [TokenKind].
 */
internal fun KotlinComplexityParser.skipBalanced(open: TokenKind, close: TokenKind) {
    if (tokens.kind != open)
        return
    tokens.advance()
    var depth = 1
    var prevKind: TokenKind? = null
    while (tokens.kind != TokenKind.EOF && depth > 0) {
        when (val currentKind = tokens.kind) {
            open -> {
                depth++
                tokens.advance()
                prevKind = currentKind
            }
            close -> {
                depth--
                tokens.advance()
                prevKind = currentKind
            }
            TokenKind.IDENTIFIER -> {
                if (functionTracker != null)
                    recordBalancedIdentifierIfCallable(prevKind)
                else
                    tokens.advance()
                prevKind = TokenKind.IDENTIFIER
            }
            else -> {
                tokens.advance()
                prevKind = currentKind
            }
        }
    }
}

/**
 * Advances past an identifier in a skipped group and records it if used as a callable site.
 *
 * @param prevKind Token kind immediately preceding the identifier.
 */
internal fun KotlinComplexityParser.recordBalancedIdentifierIfCallable(prevKind: TokenKind?) {
    val copied = tokens.copyCurrentText(balancedScratch)
    val fallback = if (copied < 0)
        tokens.text
    else
        null
    tokens.advance()
    if (!isBalancedCallableSite(prevKind, tokens.kind))
        return
    val name = fallback ?: String(balancedScratch, 0, copied)
    functionTracker?.recordCall(name)
}

/**
 * Returns whether an identifier between [prevKind] and [nextKind] is a function call or ref.
 *
 * @param prevKind Token kind before the identifier.
 * @param nextKind Token kind after the identifier.
 * @return True for `::name`, `name(...)`, `name<...>`, or `name { ... }`.
 */
internal fun KotlinComplexityParser.isBalancedCallableSite(
    prevKind: TokenKind?,
    nextKind: TokenKind
): Boolean =
    prevKind == TokenKind.DOUBLE_COLON ||
        nextKind == TokenKind.LPAREN ||
        nextKind == TokenKind.LT ||
        nextKind == TokenKind.LBRACE

/**
 * Skips balanced `<...>` generic type parameter or argument lists.
 */
internal fun KotlinComplexityParser.skipAngleBrackets() {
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
