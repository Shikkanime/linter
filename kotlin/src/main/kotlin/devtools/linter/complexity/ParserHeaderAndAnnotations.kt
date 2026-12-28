package devtools.linter.complexity

internal class ParserHeaderAndAnnotations(private val parser: KotlinComplexityParser) {
    /**
     * Consumes a `package` header while disabling identifier usage and pattern tracking.
     */
    fun parsePackageHeader() {
        parser.hasPackageDeclaration = true
        val trackPkg = parser.styleOptions.enabled && parser.styleOptions.sameModuleExtension
        val pkgBuilder = if (trackPkg)
            StringBuilder()
        else
            null
        parser.tokens.recordIdentifierUsage = false
        try {
            parser.tokens.advance()
            while (parser.tokens.kind == TokenKind.IDENTIFIER || parser.tokens.kind == TokenKind.DOT) {
                if (parser.tokens.hadNewlineBefore)
                    break
                if (pkgBuilder != null) {
                    if (parser.tokens.kind == TokenKind.DOT)
                        pkgBuilder.append('.')
                    else
                        pkgBuilder.append(parser.tokens.text)
                }
                parser.tokens.advance()
            }
            if (pkgBuilder != null)
                parser.currentPackageName = pkgBuilder.toString()
            if (parser.tokens.kind == TokenKind.SEMICOLON)
                parser.tokens.advance()
        } finally {
            parser.tokens.recordIdentifierUsage = true
        }
    }

    /**
     * Consumes an `import` directive and registers non-wildcard, non-operator imports.
     */
    fun parseImportHeader() {
        val importLine = parser.tokens.line
        parser.tokens.recordIdentifierUsage = false
        try {
            parser.tokens.advance()
            val parsed = readImportPathAndName()
            if (parsed != null) {
                if (parser.importTracker != null)
                    parser.importTracker.addImport(importLine, parsed.first, parsed.second)
                recordExplicitImportTarget(parsed.first, parsed.second)
            }
            if (parser.tokens.kind == TokenKind.SEMICOLON)
                parser.tokens.advance()
        } finally {
            parser.tokens.recordIdentifierUsage = true
        }
    }

    /**
     * Records an explicit non-wildcard import mapping its simple name or alias to the full path.
     *
     * @param fullImport Raw import path, possibly ending with ` as Alias`.
     * @param effectiveName Imported simple name or alias identifier.
     */
    private fun recordExplicitImportTarget(fullImport: String, effectiveName: String) {
        if (!parser.styleOptions.enabled || !parser.styleOptions.sameModuleExtension)
            return
        val rawPath = fullImport.substringBefore(" as ")
        val map = parser.explicitImportPackages
            ?: HashMap<String, String>(8)
                .also { parser.explicitImportPackages = it }
        map[effectiveName] = rawPath
    }

    /**
     * Reads the dot-separated import path and effective simple name (or alias) from an `import`.
     *
     * @return Pair of full import path and effective simple identifier, or null for wildcards/operators.
     */
    private fun readImportPathAndName(): Pair<String, String>? {
        val pathBuilder = StringBuilder()
        var lastSegment = ""

        while (parser.tokens.kind != TokenKind.EOF && !parser.tokens.hadNewlineBefore) {
            when (parser.tokens.kind) {
                TokenKind.SEMICOLON, TokenKind.KW_AS -> break
                TokenKind.DOT -> {
                    pathBuilder.append('.')
                    parser.tokens.advance()
                }
                TokenKind.OPERATOR -> {
                    parser.tokens.advance()
                    return null
                }
                else -> {
                    if (!isImportNameToken(parser.tokens.kind))
                        break
                    lastSegment = parser.tokens.text
                    pathBuilder.append(lastSegment)
                    parser.tokens.advance()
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
    private fun isImportNameToken(kind: TokenKind): Boolean =
        kind == TokenKind.IDENTIFIER || isSoftKeywordToken(kind)

    /**
     * Reads an optional `as Alias` suffix at the end of an import statement.
     *
     * @param pathBuilder Buffer holding the base import path.
     * @return Alias identifier if present, or null otherwise.
     */
    private fun readOptionalImportAlias(pathBuilder: StringBuilder): String? {
        if (parser.tokens.kind != TokenKind.KW_AS || parser.tokens.hadNewlineBefore)
            return null
        parser.tokens.advance()
        if (parser.tokens.kind != TokenKind.IDENTIFIER || parser.tokens.hadNewlineBefore)
            return null
        val alias = parser.tokens.text
        pathBuilder.append(" as ")
            .append(alias)
        parser.tokens.advance()
        return alias
    }

    /**
     * Returns whether [kind] is a soft keyword allowed inside qualified names and declarations.
     *
     * @param kind Token classification to test.
     * @return True when [kind] is a soft Kotlin keyword.
     */
    fun isSoftKeywordToken(kind: TokenKind): Boolean =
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
    fun stepDeclarationIdentifier(scope: List<String>, state: DeclarationState) {
        val propertyName = state.lastPropertyName
        if (propertyName != null && isPropertyAccessorToken()) {
            val accessorStartLine = if (state.startLine > 0)
                state.startLine
            else
                parser.tokens.line
            val accessorIndent = if (state.startIndent >= 0)
                state.startIndent
            else
                parser.tokens.lineIndent
            if (isAccessorSameLineViolation(accessorStartLine, state)) {
                parser.collector.addStyle(
                    "accessor-newline",
                    accessorStartLine,
                    "Property accessor '${parser.tokens.text}' for '$propertyName' must be placed on a new line."
                )
            }
            parser.propertyHandler.parsePropertyAccessor(
                scope = scope,
                propName = propertyName,
                suppressed = state.suppressed || state.lastPropertySuppressed,
                immutableEligible = state.lastPropertyIsImmutableEligible,
                accessorIndent = accessorIndent
            )
            state.lastPropertyEndLine = parser.tokens.previousLine
            state.lastPropertyIsImmutableEligible = false
            state.lastPropertySuppressed = false
            resetNonPropertyDeclarationState(state)
            return
        }
        applyModifierIfPresent(state)
        parser.tokens.advance()
    }

    /**
     * Checks whether a property accessor starts on the same line the property ended on.
     *
     * @param accessorStartLine Starting line of the accessor (including its modifiers/annotations).
     * @param state Pending declaration state holding [DeclarationState.lastPropertyEndLine].
     * @return True when an `accessor-newline` style violation applies.
     */
    private fun isAccessorSameLineViolation(
        accessorStartLine: Int,
        state: DeclarationState
    ): Boolean {
        if (!parser.styleOptions.enabled || !parser.styleOptions.accessorNewLine || state.suppressed)
            return false
        return accessorStartLine == state.lastPropertyEndLine
    }

    /**
     * Updates [state] if the current identifier is a Kotlin declaration modifier word.
     *
     * @param state Pending declaration state.
     */
    private fun applyModifierIfPresent(state: DeclarationState) {
        if (!isModifierWord(parser.tokens.text)) {
            state.lastPropertyName = null
            state.lastPropertyEndLine = -1
            state.startTokenIndex = -1
            state.startLine = -1
            return
        }
        parser.markDeclarationStartIfUnset(state)
        when {
            parser.tokens.textEquals("private") -> state.visibility = "private"
            parser.tokens.textEquals("internal") -> state.visibility = "internal"
            parser.tokens.textEquals("protected") -> state.visibility = "protected"
            parser.tokens.textEquals("public") -> state.visibility = "public"
            parser.tokens.textEquals("const") -> state.isConst = true
            parser.tokens.textEquals("override") -> {
                state.isOverride = true
                state.excludedFromUnused = true
            }
            parser.tokens.textEquals("open") ||
                parser.tokens.textEquals("abstract") -> state.isOpenOrAbstract = true
            parser.tokens.textEquals("sealed") -> state.isSealedOrExternal = true
            isExclusionModifier() -> {
                state.excludedFromUnused = true
                if (parser.tokens.textEquals("external"))
                    state.isSealedOrExternal = true
            }
        }
    }

    /**
     * Returns whether the current modifier token excludes a function from unused-function reporting.
     *
     * @return True for `operator`, `abstract`, `expect`, `actual`, or `external`.
     */
    private fun isExclusionModifier(): Boolean =
        parser.tokens.textEquals("operator") ||
            parser.tokens.textEquals("abstract") ||
            parser.tokens.textEquals("expect") ||
            parser.tokens.textEquals("actual") ||
            parser.tokens.textEquals("external")

    /**
     * Resets all pending declaration metadata including the trailing property accessor context.
     *
     * @param state Pending declaration state.
     */
    fun resetDeclarationState(state: DeclarationState) {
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
    fun resetNonPropertyDeclarationState(state: DeclarationState) {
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
    private fun isPropertyAccessorToken(): Boolean =
        parser.tokens.text == "get" || parser.tokens.text == "set"

    /**
     * Returns whether [word] belongs to the set of recognized Kotlin declaration modifiers.
     *
     * @param word Identifier text to check.
     * @return True when [word] is a declaration modifier.
     */
    fun isModifierWord(word: String): Boolean =
        word in KotlinComplexityParser.MODIFIER_WORDS

    /**
     * Consumes an annotation on an enum entry or constructor parameter and reports `@Suppress`.
     *
     * @return True when the skipped annotation was `@Suppress`.
     */
    fun skipAnnotationAndCaptureSuppress(): Boolean {
        parser.tokens.advance()
        if (parser.tokens.kind == TokenKind.LBRACKET) {
            skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
            return false
        }
        val annotationName = readAnnotationName(isTopLevel = false) ?: return false
        if (parser.tokens.kind == TokenKind.LT)
            skipAngleBrackets()
        if (parser.tokens.kind == TokenKind.LPAREN)
            skipBalanced(TokenKind.LPAREN, TokenKind.RPAREN)
        return annotationName == "Suppress"
    }

    /**
     * Consumes an `@Annotation` (or `@[...]` use-site group) and records state on [state].
     *
     * @param state Optional declaration state updated with test, MockK, or suppress flags.
     * @param isTopLevel True at file top level so pre-import annotation identifiers are tracked.
     */
    fun skipAnnotation(
        state: DeclarationState? = null,
        isTopLevel: Boolean = false
    ) {
        parser.tokens.advance()
        if (parser.tokens.kind == TokenKind.LBRACKET) {
            skipBalanced(TokenKind.LBRACKET, TokenKind.RBRACKET)
            return
        }
        val annotationName = readAnnotationName(isTopLevel) ?: return
        applyAnnotationState(annotationName, state)
        if (parser.tokens.kind == TokenKind.LT)
            skipAngleBrackets()
        if (parser.tokens.kind == TokenKind.LPAREN)
            skipAnnotationArguments(annotationName, state, isTopLevel)
    }

    /**
     * Records entrypoint, JUnit test, `@Nested`, `@DisplayName`, and `@MockK` annotation flags.
     *
     * @param annotationName Simple name of the parsed annotation.
     * @param state Target declaration state, or null when skipping nested annotations.
     */
    private fun applyAnnotationState(annotationName: String, state: DeclarationState?) {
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
    private fun readAnnotationName(isTopLevel: Boolean): String? {
        var name = consumeAnnotationSegment(isTopLevel)
        while (parser.tokens.kind == TokenKind.DOT || parser.tokens.kind == TokenKind.COLON) {
            parser.tokens.advance()
            if (parser.tokens.kind == TokenKind.LBRACKET) {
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
    private fun consumeAnnotationSegment(isTopLevel: Boolean): String {
        if (parser.tokens.kind != TokenKind.IDENTIFIER)
            return ""
        val segment = parser.tokens.text
        if (isTopLevel && parser.importTracker != null)
            parser.addPreImportIdentifier(segment)
        parser.tokens.advance()
        return segment
    }

    /**
     * Skips `( ... )` arguments of an annotation while inspecting `@Suppress` and `@ExtendWith`.
     *
     * @param annotationName Simple annotation name.
     * @param state Optional pending declaration state.
     * @param isTopLevel True at file top level.
     */
    private fun skipAnnotationArguments(
        annotationName: String,
        state: DeclarationState?,
        isTopLevel: Boolean
    ) {
        if (annotationName == "Suppress" && state != null) {
            state.excludedFromUnused = true
            state.suppressed = true
        }
        val trackPreImport = isTopLevel && parser.importTracker != null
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
    private fun scanAnnotationArgumentTokens(
        state: DeclarationState?,
        trackPreImport: Boolean,
        trackExtendWith: Boolean
    ) {
        parser.tokens.advance()
        var depth = 1
        while (parser.tokens.kind != TokenKind.EOF && depth > 0) {
            when (parser.tokens.kind) {
                TokenKind.LPAREN -> depth++
                TokenKind.RPAREN -> depth--
                TokenKind.IDENTIFIER ->
                    handleAnnotationArgumentIdentifier(state, trackPreImport, trackExtendWith)
                else -> {}
            }
            parser.tokens.advance()
        }
    }

    /**
     * Processes an identifier inside annotation arguments for import usage and `MockKExtension`.
     *
     * @param state Optional pending declaration state.
     * @param trackPreImport True when recording pre-import identifiers.
     * @param trackExtendWith True when checking for `MockKExtension`.
     */
    private fun handleAnnotationArgumentIdentifier(
        state: DeclarationState?,
        trackPreImport: Boolean,
        trackExtendWith: Boolean
    ) {
        if (trackPreImport)
            parser.addPreImportIdentifier(parser.tokens.text)
        if (trackExtendWith && parser.tokens.textEquals("MockKExtension"))
            state?.hasMockKExtension = true
    }

    /**
     * Skips a balanced delimited block from [open] to [close], recording callable references.
     *
     * @param open Opening delimiter [TokenKind].
     * @param close Matching closing delimiter [TokenKind].
     */
    fun skipBalanced(open: TokenKind, close: TokenKind) {
        if (parser.tokens.kind != open)
            return
        parser.tokens.advance()
        var depth = 1
        var prevKind: TokenKind? = null
        while (parser.tokens.kind != TokenKind.EOF && depth > 0) {
            when (val currentKind = parser.tokens.kind) {
                open -> {
                    depth++
                    parser.tokens.advance()
                    prevKind = currentKind
                }
                close -> {
                    depth--
                    parser.tokens.advance()
                    prevKind = currentKind
                }
                TokenKind.IDENTIFIER -> {
                    if (parser.functionTracker != null)
                        recordBalancedIdentifierIfCallable(prevKind)
                    else
                        parser.tokens.advance()
                    prevKind = TokenKind.IDENTIFIER
                }
                else -> {
                    parser.tokens.advance()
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
    fun recordBalancedIdentifierIfCallable(prevKind: TokenKind?) {
        val copied = parser.tokens.copyCurrentText(parser.balancedScratch)
        val fallback = if (copied < 0)
            parser.tokens.text
        else
            null
        parser.tokens.advance()
        if (!isBalancedCallableSite(prevKind, parser.tokens.kind))
            return
        val name = fallback ?: String(parser.balancedScratch, 0, copied)
        parser.functionTracker?.recordCall(name)
    }

    /**
     * Returns whether an identifier between [prevKind] and [nextKind] is a function call or ref.
     *
     * @param prevKind Token kind before the identifier.
     * @param nextKind Token kind after the identifier.
     * @return True for `::name`, `name(...)`, `name<...>`, or `name { ... }`.
     */
    private fun isBalancedCallableSite(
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
    fun skipAngleBrackets() {
        if (parser.tokens.kind != TokenKind.LT)
            return
        parser.tokens.advance()
        var depth = 1
        while (parser.tokens.kind != TokenKind.EOF && depth > 0) {
            when (parser.tokens.kind) {
                TokenKind.LT -> depth++
                TokenKind.GT -> depth--
                TokenKind.LBRACE, TokenKind.SEMICOLON -> return
                else -> {}
            }
            parser.tokens.advance()
        }
    }
}
