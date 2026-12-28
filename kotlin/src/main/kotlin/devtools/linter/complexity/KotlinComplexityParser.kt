package devtools.linter.complexity

import devtools.linter.ConventionViolation
import devtools.linter.FunctionReport
import devtools.linter.Increment
import devtools.linter.LintPathSupport
import devtools.linter.conventions.ConventionOptions
import devtools.linter.conventions.TokenPatternMatcher
import devtools.linter.kdoc.KDocBuffer
import devtools.linter.kdoc.KDocOptions
import devtools.linter.style.LambdaMethodReferenceTracker
import devtools.linter.style.StyleOptions
import devtools.linter.unused.FunctionUsageTracker
import devtools.linter.unused.UnusedImportTracker

internal class KotlinComplexityParser(
    internal val tokens: KotlinTokenStream,
    internal val displayPath: String,
    internal val scoreComplexity: Boolean = true,
    internal val importTracker: UnusedImportTracker? = null,
    internal val functionTracker: FunctionUsageTracker? = null,
    internal val kdocOptions: KDocOptions = KDocOptions(enabled = false),
    internal val checkConstantOrder: Boolean = false,
    internal val checkNestedClassOrder: Boolean = false,
    internal val styleOptions: StyleOptions = StyleOptions(enabled = false),
    internal val conventionOptions: ConventionOptions = ConventionOptions(enabled = false),
    private val patternMatcher: TokenPatternMatcher? = null
) {
    companion object {
        private val REUSABLE_IDENT_SCRATCH: ThreadLocal<CharArray> = ThreadLocal.withInitial {
            CharArray(128)
        }

        private val REUSABLE_PARAM_NAMES: ThreadLocal<ArrayList<String>> = ThreadLocal.withInitial {
            ArrayList(8)
        }

        internal val MODIFIER_WORDS: Set<String> = setOf(
            "private",
            "protected",
            "internal",
            "public",
            "inline",
            "external",
            "override",
            "open",
            "final",
            "abstract",
            "sealed",
            "data",
            "inner",
            "value",
            "annotation",
            "suspend",
            "tailrec",
            "operator",
            "infix",
            "const",
            "lateinit",
            "expect",
            "actual"
        )

        internal val TEST_ANNOTATIONS: Set<String> = setOf(
            "Test",
            "ParameterizedTest",
            "RepeatedTest",
            "TestFactory",
            "BeforeEach",
            "AfterEach",
            "BeforeAll",
            "AfterAll"
        )

        internal val TEST_METHOD_ANNOTATIONS: Set<String> = setOf(
            "Test",
            "ParameterizedTest",
            "RepeatedTest",
            "TestFactory"
        )

        internal val MOCKK_PROPERTY_ANNOTATIONS: Set<String> = setOf(
            "MockK",
            "InjectMockKs",
            "RelaxedMockK",
            "SpyK"
        )

        internal val ENTRYPOINT_ANNOTATIONS: Set<String> = setOf(
            "Test",
            "ParameterizedTest",
            "RepeatedTest",
            "TestFactory",
            "BeforeEach",
            "AfterEach",
            "BeforeAll",
            "AfterAll",
            "TaskAction",
            "Get",
            "Post",
            "Put",
            "Delete",
            "Patch",
            "RequestMapping",
            "GetMapping",
            "PostMapping",
            "PutMapping",
            "DeleteMapping",
            "PatchMapping",
            "Scheduled",
            "EventListener",
            "Bean",
            "Provides",
            "Single",
            "Factory",
            "Module"
        )
    }

    internal val containerHandler = ParserContainerHandler(this)
    internal val containerHeader = ParserContainerHeader(this)
    internal val functionHandler = ParserFunctionHandler(this)
    internal val functionSignature = ParserFunctionSignature(this)
    internal val propertyHandler = ParserPropertyHandler(this)
    internal val headerAndAnnotations = ParserHeaderAndAnnotations(this)

    private val reports = ArrayList<FunctionReport>()
    internal val collector = LintViolationCollector(displayPath)
    private var preImportIdentifiers: ArrayList<String>? = null
    internal val balancedScratch: CharArray = REUSABLE_IDENT_SCRATCH.get()
    internal val paramNamesScratch: ArrayList<String> = REUSABLE_PARAM_NAMES.get()
        .also(ArrayList<String>::clear)
    internal val signatureInfo = SignatureInfo()
    internal val functionKDocSnapshot = KDocBuffer()
    private val methodRefTracker: LambdaMethodReferenceTracker? =
        if (styleOptions.enabled && (styleOptions.methodReference || styleOptions.filterNotNull))
            LambdaMethodReferenceTracker()
        else
            null
    internal val containerStack: ArrayList<ContainerValState> = ArrayList(4)
    internal val immutableGetterInspector = ImmutableGetterInspector()
    internal var hasPackageDeclaration: Boolean = false
    internal var topLevelDtoClassCount: Int = 0
    internal var lastPropNullableDefaultNull: Boolean = false
    internal var lastPropHasInitializer: Boolean = false
    internal var lastFunctionNameWasBacktick: Boolean = false
    internal var lastFunctionHasTypeParams: Boolean = false
    internal var lastFunctionHasDefaultParam: Boolean = false
    internal val moduleRoot: String = LintPathSupport.moduleRoot(displayPath)
    internal var currentPackageName: String = ""
    internal var declaredTypes: ArrayList<DeclaredType>? = null
    internal var extensionDeclarations: ArrayList<ExtensionDeclaration>? = null
    internal var explicitImportPackages: HashMap<String, String>? = null
    internal val fnTypeParamScratch: ArrayList<String> = ArrayList(4)
    internal val receiverSegmentsScratch: ArrayList<String> = ArrayList(4)
    internal var lastExtensionReceiverSimple: String? = null
    internal var lastExtensionReceiverQualified: String? = null
    internal var lastPropReceiverSimple: String? = null
    internal var lastPropReceiverQualified: String? = null

    /**
     * Parses declarations from [tokens] in a single streaming pass and returns all enabled rule outputs.
     *
     * @return [ParsedFileResult] produced by the single-pass parse.
     */
    fun parseAll(): ParsedFileResult {
        parseDeclarationBlock(
            scope = emptyList(),
            stopAtRBrace = false,
            isEnumBody = false,
            enclosingMockKExtension = false,
            containerName = "<file>",
            containerLine = 1,
            openLine = 1,
            baseIndent = 0
        )
        tokens.drainRemaining()
        flushPreImportIdentifiers()
        checkMissingPackage()
        val conventions = mergeConventions(collector.conventionsList(), patternMatcher?.finish())
        return ParsedFileResult(
            complexityReports = reports,
            unusedImports = importTracker?.finish() ?: emptyList(),
            unusedPrivateFunctions = functionTracker?.findUnusedPrivateFunctions() ?: emptyList(),
            nonPrivateDeclarations = functionTracker?.nonPrivateDeclarations() ?: emptyList(),
            calledNames = functionTracker?.referencedCallNames() ?: emptySet(),
            kdocViolations = collector.kdocList(),
            constantOrderViolations = collector.constantOrderList(),
            nestedClassOrderViolations = collector.nestedClassOrderList(),
            styleViolations = collector.styleList(),
            conventionViolations = conventions,
            declaredTypes = declaredTypes ?: emptyList(),
            extensionDeclarations = extensionDeclarations ?: emptyList(),
            explicitImportPackages = explicitImportPackages ?: emptyMap()
        )
    }

    /**
     * Reports a missing `package` declaration when required by [conventionOptions].
     */
    private fun checkMissingPackage() {
        if (!conventionOptions.enabled || !conventionOptions.requirePackageDeclaration)
            return
        if (!hasPackageDeclaration)
            collector.addConvention("missing-package", 1, "Kotlin file must declare a package.")
    }

    /**
     * Merges parser-collected convention violations with token-sequence pattern matches.
     *
     * @param parserViolations Violations emitted during structural parsing.
     * @param patternViolations Violations emitted by [TokenPatternMatcher], or null.
     * @return Combined violation list without copying when either list is empty.
     */
    private fun mergeConventions(
        parserViolations: List<ConventionViolation>,
        patternViolations: List<ConventionViolation>?
    ): List<ConventionViolation> {
        if (patternViolations.isNullOrEmpty())
            return parserViolations
        if (parserViolations.isEmpty())
            return patternViolations
        val combined = ArrayList<ConventionViolation>(parserViolations.size + patternViolations.size)
        combined.addAll(parserViolations)
        combined.addAll(patternViolations)
        return combined
    }

    /**
     * Marks any import referenced by file-level annotations encountered before `import` headers.
     */
    private fun flushPreImportIdentifiers() {
        val tracker = importTracker ?: return
        val ids = preImportIdentifiers ?: return
        for (name in ids) {
            val chars = name.toCharArray()
            tracker.markUsedFromChars(chars, 0, chars.size)
        }
    }

    /**
     * Records an identifier seen inside top-level `@file:` annotations for deferred import resolution.
     *
     * @param name Identifier name to resolve against imports once parsed.
     */
    internal fun addPreImportIdentifier(name: String) {
        val target = preImportIdentifiers
            ?: ArrayList<String>(4)
                .also { preImportIdentifiers = it }
        target.add(name)
    }

    /**
     * Parses declarations at file or container scope and checks MockK extension requirements on exit.
     *
     * @param scope Enclosing container names.
     * @param stopAtRBrace True when parsing inside `{ ... }` of a container or enum entry.
     * @param isEnumBody True when enum constants precede semicolon-delimited members.
     * @param enclosingMockKExtension True when an enclosing class declared `@ExtendWith(MockKExtension::class)`.
     * @param containerName Simple name of the current container for diagnostics.
     * @param containerLine One-based opening line of the current container.
     * @param openLine One-based opening line number of `{`.
     * @param baseIndent Leading indentation of the container declaration header.
     * @return True if any constant or constant-bearing companion object was declared in this block.
     */
    internal fun parseDeclarationBlock(
        scope: List<String>,
        stopAtRBrace: Boolean,
        isEnumBody: Boolean,
        enclosingMockKExtension: Boolean,
        containerName: String,
        containerLine: Int,
        openLine: Int,
        baseIndent: Int
    ): Boolean {
        var reportedInnerIndent = false
        if (isEnumBody)
            reportedInnerIndent = containerHeader.parseEnumEntries(scope, openLine, baseIndent)

        val state = DeclarationState()
        val orderState = BlockOrderState(hasMockKExtension = enclosingMockKExtension)
        while (tokens.kind != TokenKind.EOF) {
            if (stopAtRBrace && tokens.kind == TokenKind.RBRACE) {
                if (styleOptions.enabled && styleOptions.indentation)
                    collector.checkClosingBraceIndent(tokens, openLine, baseIndent)
                tokens.advance()
                checkMissingMockKExtension(orderState, containerName, containerLine)
                return orderState.foundConstant
            }

            if (shouldCheckDeclarationBlockIndent(stopAtRBrace, state.suppressed))
                reportedInnerIndent = collector.checkBlockChildIndent(
                    tokens = tokens,
                    openLine = openLine,
                    baseIndent = baseIndent,
                    alreadyReported = reportedInnerIndent
                )
            val before = tokens.tokenIndex
            stepDeclaration(scope, state, orderState)
            if (tokens.tokenIndex == before)
                tokens.advance()
        }
        checkMissingMockKExtension(orderState, containerName, containerLine)
        return orderState.foundConstant
    }

    /**
     * Returns whether indentation checks apply to direct members inside the current container block.
     *
     * @param stopAtRBrace True when parsing inside a `{ ... }` container body.
     * @param suppressed True when `@Suppress` applies to the next declaration.
     * @return True when [collector] should check child indentation.
     */
    private fun shouldCheckDeclarationBlockIndent(stopAtRBrace: Boolean, suppressed: Boolean): Boolean =
        stopAtRBrace &&
            styleOptions.enabled &&
            styleOptions.indentation &&
            !suppressed

    /**
     * Emits a `test-mockk-extension` violation if a test class used `@MockK` without `MockKExtension`.
     *
     * @param orderState Accumulated block state including MockK property usage and extension flag.
     * @param containerName Simple name of the container leaving scope.
     * @param containerLine Opening line number of the container.
     */
    private fun checkMissingMockKExtension(
        orderState: BlockOrderState,
        containerName: String,
        containerLine: Int
    ) {
        if (!conventionOptions.enabled || !conventionOptions.isTestFile)
            return
        if (conventionOptions.requireMockKExtension && orderState.sawMockKProperty) {
            if (!orderState.hasMockKExtension) {
                collector.addConvention(
                    "test-mockk-extension",
                    containerLine,
                    "Test class '$containerName' uses @MockK/@InjectMockKs " +
                        "without @ExtendWith(MockKExtension::class)."
                )
            }
        }
    }

    /**
     * Dispatches the next top-level or member declaration inside a declaration block.
     *
     * @param scope Enclosing container names.
     * @param state Mutable modifiers/annotations state for the pending declaration.
     * @param orderState Ordering and MockK usage state for the current container block.
     */
    private fun stepDeclaration(
        scope: List<String>,
        state: DeclarationState,
        orderState: BlockOrderState
    ) {
        if (styleOptions.enabled && styleOptions.indentation && !state.suppressed)
            collector.checkLineIndentation(tokens)
        when (tokens.kind) {
            TokenKind.KW_PACKAGE -> headerAndAnnotations.parsePackageHeader()
            TokenKind.KW_IMPORT -> headerAndAnnotations.parseImportHeader()
            TokenKind.AT -> stepAnnotationDeclaration(scope, state)
            TokenKind.KW_COMPANION -> stepCompanionKeyword(state)
            TokenKind.KW_ENUM -> stepEnumKeyword(state)
            TokenKind.KW_CLASS,
            TokenKind.KW_INTERFACE,
            TokenKind.KW_OBJECT -> {
                markDeclarationStartIfUnset(state)
                containerHandler.handleContainerDeclaration(scope, state, orderState)
            }
            TokenKind.KW_FUN -> {
                markDeclarationStartIfUnset(state)
                functionHandler.parseMemberFunction(scope, state, orderState)
                headerAndAnnotations.resetDeclarationState(state)
            }
            TokenKind.KW_VAL,
            TokenKind.KW_VAR -> propertyHandler.handlePropertyDeclaration(scope, state, orderState)
            TokenKind.KW_CONSTRUCTOR -> stepConstructorDeclaration(scope, state, orderState)
            TokenKind.KW_INIT -> stepInitDeclaration(scope, state, orderState)
            TokenKind.KW_TYPEALIAS -> {
                functionHandler.skipTypeAlias()
                headerAndAnnotations.resetDeclarationState(state)
            }
            TokenKind.LBRACE -> {
                headerAndAnnotations.skipBalanced(TokenKind.LBRACE, TokenKind.RBRACE)
                headerAndAnnotations.resetDeclarationState(state)
            }
            TokenKind.IDENTIFIER -> headerAndAnnotations.stepDeclarationIdentifier(scope, state)
            else -> {
                headerAndAnnotations.resetDeclarationState(state)
                tokens.advance()
            }
        }
    }

    /**
     * Records declaration start metadata and consumes an annotation on a declaration.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     */
    private fun stepAnnotationDeclaration(scope: List<String>, state: DeclarationState) {
        markDeclarationStartIfUnset(state)
        headerAndAnnotations.skipAnnotation(state, isTopLevel = scope.isEmpty())
    }

    /**
     * Marks `companion` modifier presence before a `companion object` declaration.
     *
     * @param state Pending declaration state.
     */
    private fun stepCompanionKeyword(state: DeclarationState) {
        markDeclarationStartIfUnset(state)
        state.pendingCompanion = true
        state.lastPropertyName = null
        state.lastPropertyEndLine = -1
        tokens.advance()
    }

    /**
     * Marks `enum` modifier presence before an `enum class` declaration.
     *
     * @param state Pending declaration state.
     */
    private fun stepEnumKeyword(state: DeclarationState) {
        markDeclarationStartIfUnset(state)
        state.pendingEnum = true
        state.lastPropertyName = null
        state.lastPropertyEndLine = -1
        tokens.advance()
    }

    /**
     * Parses a secondary `constructor` declaration and updates container ordering state.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     * @param orderState Container ordering state.
     */
    private fun stepConstructorDeclaration(
        scope: List<String>,
        state: DeclarationState,
        orderState: BlockOrderState
    ) {
        orderState.seenNonConstantMember = true
        orderState.seenNonNestedMember = true
        functionHandler.parseSecondaryConstructor(scope, state.suppressed)
        headerAndAnnotations.resetDeclarationState(state)
    }

    /**
     * Parses a class `init` block and updates container ordering state.
     *
     * @param scope Enclosing container names.
     * @param state Pending declaration state.
     * @param orderState Container ordering state.
     */
    private fun stepInitDeclaration(
        scope: List<String>,
        state: DeclarationState,
        orderState: BlockOrderState
    ) {
        orderState.seenNonConstantMember = true
        orderState.seenNonNestedMember = true
        functionHandler.parseClassInitializer(scope, state.suppressed)
        headerAndAnnotations.resetDeclarationState(state)
    }

    /**
     * Captures the starting token index and line number of a declaration if not already set.
     *
     * @param state Pending declaration state.
     */
    internal fun markDeclarationStartIfUnset(state: DeclarationState) {
        if (state.startTokenIndex < 0) {
            state.startTokenIndex = tokens.tokenIndex
            state.startLine = tokens.line
            state.startIndent = tokens.lineIndent
        }
    }

    /**
     * Scores a `{ ... }` block or `= expr` function body and returns its complexity increments.
     *
     * @param functionName Function simple identifier for recursion checks, or null.
     * @param isBlock True when scoring a `{ ... }` block rather than an expression body.
     * @param stopAtAccessor True when scoring a property accessor expression body.
     * @param suppressed True when `@Suppress` applies to the enclosing declaration.
     * @param baseIndent Leading indentation of the declaration header.
     * @return Collected Sonar S3776 complexity [Increment] entries.
     */
    internal fun scoreFunctionBody(
        functionName: String?,
        isBlock: Boolean,
        stopAtAccessor: Boolean = false,
        suppressed: Boolean = false,
        baseIndent: Int = tokens.lineIndent
    ): List<Increment> {
        val scorer = createScorer(functionName, suppressed)
        if (isBlock)
            scorer.scoreBlock(nesting = 0, baseIndent = baseIndent)
        else
            scorer.scoreExpression(
                nesting = 0,
                allowComma = false,
                stopAtAccessor = stopAtAccessor
            )
        return scorer.increments
    }

    /**
     * Creates a [BodyComplexityScorer] configured with the parser's style and convention options.
     *
     * @param functionName Enclosing function simple identifier, or null.
     * @param suppressed True when `@Suppress` applies to the enclosing declaration.
     * @return Configured [BodyComplexityScorer] instance.
     */
    internal fun createScorer(functionName: String?, suppressed: Boolean): BodyComplexityScorer =
        BodyComplexityScorer(
            tokens = tokens,
            functionName = functionName,
            functionTracker = functionTracker,
            identScratch = balancedScratch,
            collector = collector,
            styleOptions = styleOptions,
            forbidLocalPropertyKDoc = kdocOptions.enabled && kdocOptions.forbidOnProperties,
            forbidDirectMockK = isDirectMockKCheckEnabled(),
            suppressed = suppressed,
            methodRefTracker = methodRefTracker
        )

    /**
     * Returns whether direct `mockk()` calls should be flagged inside expressions in this file.
     *
     * @return True in test execution files that are not `*Builder.kt` helpers.
     */
    private fun isDirectMockKCheckEnabled(): Boolean =
        conventionOptions.enabled &&
            conventionOptions.isTestFile &&
            conventionOptions.forbidDirectMockK &&
            !conventionOptions.isMockKBuilderFile

    /**
     * Records a [FunctionReport] qualified by [scope] and [name].
     *
     * @param scope Enclosing container names.
     * @param name Function or accessor simple name.
     * @param line One-based declaration line number.
     * @param increments Complexity increments recorded in the body.
     */
    internal fun recordReport(
        scope: List<String>,
        name: String,
        line: Int,
        increments: List<Increment>
    ) {
        recordQualifiedReport(qualify(scope, name), line, increments)
    }

    /**
     * Appends a [FunctionReport] for [qualifiedName] to [reports].
     *
     * @param qualifiedName Fully qualified container-and-member name.
     * @param line One-based declaration line number.
     * @param increments Complexity increments recorded in the body.
     */
    internal fun recordQualifiedReport(
        qualifiedName: String,
        line: Int,
        increments: List<Increment>
    ) {
        reports.add(
            FunctionReport(
                path = displayPath,
                name = qualifiedName,
                line = line,
                complexity = increments.sumOf(Increment::total),
                increments = increments
            )
        )
    }

    /**
     * Joins enclosing container [scope] segments with [name] using dot notation.
     *
     * @param scope Enclosing container names.
     * @param name Member simple name.
     * @return Qualified name string.
     */
    internal fun qualify(scope: List<String>, name: String): String =
        when (scope.size) {
            0 -> name
            1 -> "${scope[0]}.$name"
            else -> "${scope.joinToString(".")}.$name"
        }
}
