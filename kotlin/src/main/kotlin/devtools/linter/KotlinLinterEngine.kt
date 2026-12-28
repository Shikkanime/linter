package devtools.linter

import devtools.linter.complexity.CognitiveComplexityRule
import devtools.linter.complexity.DeclaredType
import devtools.linter.complexity.ExtensionDeclaration
import devtools.linter.complexity.ParsedFileResult
import devtools.linter.conventions.CompiledForbiddenPattern
import devtools.linter.conventions.ConventionOptions
import devtools.linter.conventions.ForbiddenPatternCompiler
import devtools.linter.filelength.FileLengthStreamScanner
import devtools.linter.kdoc.KDocOptions
import devtools.linter.linelength.LineLengthStreamScanner
import devtools.linter.style.FileExtensionIndex
import devtools.linter.style.SameModuleExtensionEvaluator
import devtools.linter.style.StyleOptions
import devtools.linter.unused.DeclaredFunction
import java.io.File
import java.io.FileInputStream
import java.io.Reader
import java.nio.file.Path

object KotlinLinterEngine {
    private class FileLintResult(
        val complexityReports: List<FunctionReport>,
        val lineLengthViolations: List<LineLengthViolation>,
        val fileLengthViolation: FileLengthViolation?,
        val unusedImports: List<UnusedImportViolation>,
        val unusedPrivateFunctions: List<UnusedFunctionViolation>,
        val nonPrivateDeclarations: List<DeclaredFunction>,
        val calledNames: Set<String>,
        val kdocViolations: List<KDocViolation>,
        val constantOrderViolations: List<ConstantOrderViolation>,
        val nestedClassOrderViolations: List<NestedClassOrderViolation>,
        val styleViolations: List<StyleViolation>,
        val conventionViolations: List<ConventionViolation>,
        val declaredTypes: List<DeclaredType> = emptyList(),
        val extensionDeclarations: List<ExtensionDeclaration> = emptyList(),
        val explicitImportPackages: Map<String, String> = emptyMap()
    )

    private data class ActiveAnalysisOptions(
        val kdocOptions: KDocOptions,
        val styleOptions: StyleOptions,
        val compiledPatterns: List<CompiledForbiddenPattern>
    )

    private data class FileRuleFlags(
        val runComplexity: Boolean,
        val runLineLength: Boolean,
        val runFileLength: Boolean,
        val runUnusedImports: Boolean,
        val runUnusedFunctions: Boolean,
        val runKDoc: Boolean,
        val runConstantOrder: Boolean,
        val runNestedClassOrder: Boolean,
        val runStyle: Boolean,
        val runConventions: Boolean
    ) {
        private val hasCoreTokenRules: Boolean =
            runComplexity || runUnusedImports || runUnusedFunctions

        private val hasExtraTokenRules: Boolean =
            runKDoc ||
                runConstantOrder ||
                runNestedClassOrder ||
                runStyle ||
                runConventions

        val needsTokenParse: Boolean =
            hasCoreTokenRules || hasExtraTokenRules
    }

    private const val PARALLEL_THRESHOLD: Int = 8

    private val EMPTY_PARSED_RESULT = ParsedFileResult(
        complexityReports = emptyList(),
        unusedImports = emptyList(),
        unusedPrivateFunctions = emptyList(),
        nonPrivateDeclarations = emptyList(),
        calledNames = emptySet()
    )

    private val DISABLED_KDOC_OPTIONS = KDocOptions(enabled = false)
    private val DISABLED_STYLE_OPTIONS = StyleOptions(enabled = false)
    private val DISABLED_CONVENTION_OPTIONS = ConventionOptions(enabled = false)

    private val REUSABLE_LINE_BUFFER: ThreadLocal<CharArray> = ThreadLocal.withInitial {
        CharArray(16_384)
    }

    /**
     * Discovers matching project files once and executes all enabled lint rules in a single
     * parallel buffered pass, reading each file from disk strictly once.
     *
     * @param roots Files or directories to scan.
     * @param baseDirectory Optional base directory used to render relative display paths.
     * @param request Rule selection, suffixes, thresholds, and directory exclusions.
     * @param readerFactory Optional strategy used to open a [Reader] once per discovered file.
     * @return Aggregated [LintSummary] across all analyzed files and enabled rules.
     */
    fun lintPaths(
        roots: List<Path>,
        baseDirectory: Path? = null,
        request: LintRequest = LintRequest(),
        readerFactory: ((Path) -> Reader)? = null
    ): LintSummary {
        val startNanos = System.nanoTime()
        val unionSuffixes = LintPathSupport.collectActiveSuffixes(request)
        if (unionSuffixes.isEmpty())
            return emptySummary(startNanos)

        val files = FileScanner.discoverRawFiles(roots, unionSuffixes, request.excludedDirectories)
        if (files.isEmpty())
            return emptySummary(startNanos)

        val basePrefix = FileScanner.buildBasePrefix(baseDirectory)
        val activeOptions = buildActiveOptions(request)
        val perFileResults = analyzeAll(files, basePrefix, request, activeOptions, readerFactory)
        return aggregateResults(files.size, perFileResults, request, startNanos)
    }

    /**
     * Resolves active KDoc, style, and precompiled forbidden-pattern options for [request].
     *
     * @param request Active lint configuration for the current run.
     * @return Precomputed [ActiveAnalysisOptions] shared across files.
     */
    private fun buildActiveOptions(request: LintRequest): ActiveAnalysisOptions {
        val kdocOptions = if (request.kdocEnabled) {
            KDocOptions(
                enabled = true,
                includePrivate = request.kdocIncludePrivate,
                requireReturn = request.kdocRequireReturn,
                requireReturnForUnit = request.kdocRequireReturnForUnit,
                forbidSee = request.kdocForbidSee,
                forbidOnProperties = request.kdocForbidOnProperties
            )
        } else {
            DISABLED_KDOC_OPTIONS
        }
        val styleOptions = if (request.styleEnabled) {
            StyleOptions(
                enabled = true,
                ifElseLayout = request.styleIfElseLayout,
                ifElseBraces = request.styleIfElseBraces,
                accessorNewLine = request.styleAccessorNewLine,
                expressionBodyNewLine = request.styleExpressionBodyNewLine,
                explicitReturnType = request.styleExplicitReturnType,
                redundantUnitReturnType = request.styleRedundantUnitReturnType,
                methodReference = request.styleMethodReference,
                chainedCallNewLine = request.styleChainedCallNewLine,
                indentation = request.styleIndentation,
                immutableValGetter = request.styleImmutableValGetter,
                mergeableIfReturn = request.styleMergeableIfReturn,
                consecutiveFilter = request.styleConsecutiveFilter,
                filterNotNull = request.styleFilterNotNull,
                functionalInterface = request.styleFunctionalInterface,
                sameModuleExtension = request.styleSameModuleExtension,
                maxConditionOperands = request.styleMaxConditionOperands
            )
        } else {
            DISABLED_STYLE_OPTIONS
        }
        val compiledPatterns = if (request.conventionsEnabled)
            ForbiddenPatternCompiler.compileAll(request.conventionsForbiddenPatterns)
        else
            emptyList()
        return ActiveAnalysisOptions(kdocOptions, styleOptions, compiledPatterns)
    }

    /**
     * Aggregates per-file findings and resolves cross-file unused non-private functions.
     *
     * @param fileCount Total number of analyzed files.
     * @param perFileResults Results produced for each analyzed file.
     * @param request Active lint configuration.
     * @param startNanos Monotonic start timestamp from [System.nanoTime].
     * @return Aggregated [LintSummary] across all rules.
     */
    private fun aggregateResults(
        fileCount: Int,
        perFileResults: List<FileLintResult>,
        request: LintRequest,
        startNanos: Long
    ): LintSummary {
        val complexityReports = ArrayList<FunctionReport>()
        val lineLengthViolations = ArrayList<LineLengthViolation>()
        val fileLengthViolations = ArrayList<FileLengthViolation>()
        val unusedImports = ArrayList<UnusedImportViolation>()
        val unusedFunctions = ArrayList<UnusedFunctionViolation>()
        val kdocViolations = ArrayList<KDocViolation>()
        val constantOrderViolations = ArrayList<ConstantOrderViolation>()
        val nestedClassOrderViolations = ArrayList<NestedClassOrderViolation>()
        val styleViolations = ArrayList<StyleViolation>()
        val conventionViolations = ArrayList<ConventionViolation>()

        for (result in perFileResults) {
            complexityReports.addAll(result.complexityReports)
            lineLengthViolations.addAll(result.lineLengthViolations)
            result.fileLengthViolation?.let(fileLengthViolations::add)
            unusedImports.addAll(result.unusedImports)
            appendFilteredPrivateUnused(result.unusedPrivateFunctions, request, unusedFunctions)
            kdocViolations.addAll(result.kdocViolations)
            constantOrderViolations.addAll(result.constantOrderViolations)
            nestedClassOrderViolations.addAll(result.nestedClassOrderViolations)
            styleViolations.addAll(result.styleViolations)
            conventionViolations.addAll(result.conventionViolations)
        }

        if (request.unusedFunctionsEnabled)
            appendCrossFileUnusedFunctions(perFileResults, request, unusedFunctions)

        if (request.styleEnabled && request.styleSameModuleExtension) {
            val extensionFiles = perFileResults.map { result ->
                FileExtensionIndex(
                    declaredTypes = result.declaredTypes,
                    extensionDeclarations = result.extensionDeclarations,
                    explicitImportPackages = result.explicitImportPackages
                )
            }
            SameModuleExtensionEvaluator.evaluate(extensionFiles, styleViolations)
        }

        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L
        return LintSummary(
            analyzedFiles = fileCount,
            complexityReports = complexityReports,
            lineLengthViolations = lineLengthViolations,
            fileLengthViolations = fileLengthViolations,
            unusedImports = unusedImports,
            unusedFunctions = unusedFunctions,
            kdocViolations = kdocViolations,
            constantOrderViolations = constantOrderViolations,
            nestedClassOrderViolations = nestedClassOrderViolations,
            styleViolations = styleViolations,
            conventionViolations = conventionViolations,
            durationMillis = elapsedMillis
        )
    }

    /**
     * Appends file-local unused private function violations unless excluded by path prefix.
     *
     * @param candidates File-local unused private function findings.
     * @param request Active lint configuration with path exclusions.
     * @param target Output list receiving non-excluded violations.
     */
    private fun appendFilteredPrivateUnused(
        candidates: List<UnusedFunctionViolation>,
        request: LintRequest,
        target: MutableList<UnusedFunctionViolation>
    ) {
        if (request.unusedFunctionExcludedPaths.isEmpty()) {
            target.addAll(candidates)
            return
        }
        for (violation in candidates) {
            if (!LintPathSupport.isExcludedPath(violation.path, request.unusedFunctionExcludedPaths))
                target.add(violation)
        }
    }

    /**
     * Resolves unused `internal` and `public` functions against the global set of call names.
     *
     * @param perFileResults Results produced for each analyzed file.
     * @param request Active lint configuration.
     * @param target Output list receiving unreferenced function findings.
     */
    private fun appendCrossFileUnusedFunctions(
        perFileResults: List<FileLintResult>,
        request: LintRequest,
        target: MutableList<UnusedFunctionViolation>
    ) {
        val globalCalledNames = HashSet<String>(256)
        for (result in perFileResults)
            globalCalledNames.addAll(result.calledNames)

        for (result in perFileResults)
            collectUnusedNonPrivateFromResult(result, request, globalCalledNames, target)
    }

    /**
     * Emits unused non-private function findings from a single [result] against [globalCalledNames].
     *
     * @param result Single-file lint output containing candidate declarations.
     * @param request Active lint configuration.
     * @param globalCalledNames Union of all callable names observed across analyzed files.
     * @param target Output list receiving unused function findings.
     */
    private fun collectUnusedNonPrivateFromResult(
        result: FileLintResult,
        request: LintRequest,
        globalCalledNames: Set<String>,
        target: MutableList<UnusedFunctionViolation>
    ) {
        for (decl in result.nonPrivateDeclarations) {
            if (!shouldReportNonPrivate(decl, request))
                continue
            if (decl.simpleName !in globalCalledNames) {
                target.add(
                    UnusedFunctionViolation(
                        path = decl.path,
                        name = decl.qualifiedName,
                        line = decl.line,
                        visibility = decl.visibility
                    )
                )
            }
        }
    }

    /**
     * Determines whether an unreferenced non-private [decl] should be reported under [request].
     *
     * @param decl Candidate non-private function declaration.
     * @param request Active lint configuration.
     * @return True when [decl] is in scope and not excluded by path.
     */
    private fun shouldReportNonPrivate(decl: DeclaredFunction, request: LintRequest): Boolean {
        if ((decl.visibility == "public" || decl.visibility == "protected") && !request.checkPublicFunctions)
            return false
        return !LintPathSupport.isExcludedPath(decl.path, request.unusedFunctionExcludedPaths)
    }

    /**
     * Runs [lintSingleFile] sequentially or via parallel stream depending on [files] count.
     *
     * @param files Discovered source files to inspect.
     * @param basePrefix Optional normalized base directory prefix.
     * @param request Active lint configuration.
     * @param activeOptions Precomputed rule options shared across files.
     * @param readerFactory Optional custom [Reader] factory for testing.
     * @return Per-file lint results in discovery order.
     */
    private fun analyzeAll(
        files: List<File>,
        basePrefix: String?,
        request: LintRequest,
        activeOptions: ActiveAnalysisOptions,
        readerFactory: ((Path) -> Reader)?
    ): List<FileLintResult> {
        if (files.size < PARALLEL_THRESHOLD) {
            return files.map { file ->
                lintSingleFile(file, basePrefix, request, activeOptions, readerFactory)
            }
        }

        return files.parallelStream()
            .map { file ->
                lintSingleFile(file, basePrefix, request, activeOptions, readerFactory)
            }
            .toList()
    }

    /**
     * Executes all enabled lint rules on [file] in a single streaming read.
     *
     * @param file Source file handle.
     * @param basePrefix Optional normalized base directory prefix.
     * @param request Active lint configuration.
     * @param activeOptions Precomputed rule options shared across files.
     * @param readerFactory Optional custom [Reader] factory for testing.
     * @return Collected [FileLintResult] for [file].
     */
    private fun lintSingleFile(
        file: File,
        basePrefix: String?,
        request: LintRequest,
        activeOptions: ActiveAnalysisOptions,
        readerFactory: ((Path) -> Reader)?
    ): FileLintResult {
        val displayPath = FileScanner.formatDisplayPath(file, basePrefix)
        val flags = resolveFileRuleFlags(displayPath, request)
        val lineScanner = if (flags.runLineLength)
            LineLengthStreamScanner(displayPath, request.maxLineLength)
        else
            null
        val fileLengthScanner = if (flags.runFileLength)
            FileLengthStreamScanner(
                displayPath = displayPath,
                maxLines = request.maxFileLines,
                ignoreComments = request.fileLengthIgnoreComments,
                ignoreBlankLines = request.fileLengthIgnoreBlankLines
            )
        else
            null
        val kdocOptions = if (flags.runKDoc)
            activeOptions.kdocOptions
        else
            DISABLED_KDOC_OPTIONS
        val styleOptions = if (flags.runStyle)
            activeOptions.styleOptions
        else
            DISABLED_STYLE_OPTIONS
        val conventionOptions = if (flags.runConventions)
            LintPathSupport.buildConventionOptions(displayPath, request)
        else
            DISABLED_CONVENTION_OPTIONS
        val activePatterns = if (flags.runConventions)
            ForbiddenPatternCompiler.filterForPath(activeOptions.compiledPatterns, displayPath)
        else
            emptyList()

        val parsed = executeSingleFileParse(
            file = file,
            displayPath = displayPath,
            flags = flags,
            kdocOptions = kdocOptions,
            styleOptions = styleOptions,
            conventionOptions = conventionOptions,
            activePatterns = activePatterns,
            lineScanner = lineScanner,
            fileLengthScanner = fileLengthScanner,
            readerFactory = readerFactory
        )

        val pathViolations = if (flags.runConventions)
            LintPathSupport.checkForbiddenPathSegments(displayPath, request.conventionsForbiddenPathSegments)
        else
            emptyList()
        val combinedConventions = LintPathSupport.mergePathViolations(pathViolations, parsed.conventionViolations)

        return FileLintResult(
            complexityReports = parsed.complexityReports,
            lineLengthViolations = lineScanner?.finish() ?: emptyList(),
            fileLengthViolation = fileLengthScanner?.finish(),
            unusedImports = parsed.unusedImports,
            unusedPrivateFunctions = parsed.unusedPrivateFunctions,
            nonPrivateDeclarations = parsed.nonPrivateDeclarations,
            calledNames = parsed.calledNames,
            kdocViolations = parsed.kdocViolations,
            constantOrderViolations = parsed.constantOrderViolations,
            nestedClassOrderViolations = parsed.nestedClassOrderViolations,
            styleViolations = parsed.styleViolations,
            conventionViolations = combinedConventions,
            declaredTypes = parsed.declaredTypes,
            extensionDeclarations = parsed.extensionDeclarations,
            explicitImportPackages = parsed.explicitImportPackages
        )
    }

    /**
     * Streams [file] once through either the token parser or the raw chunk scanner.
     *
     * @param file Source file handle.
     * @param displayPath Relative display path for findings.
     * @param flags Per-file rule activation flags.
     * @param kdocOptions KDoc rule options for this file.
     * @param styleOptions Style rule options for this file.
     * @param conventionOptions Convention rule options for this file.
     * @param activePatterns Precompiled forbidden patterns matching [displayPath].
     * @param lineScanner Optional line-length scanner fed per chunk.
     * @param fileLengthScanner Optional file-length scanner fed per chunk.
     * @param readerFactory Optional custom [Reader] factory for testing.
     * @return Parsed token-based rule outputs for [file].
     */
    private fun executeSingleFileParse(
        file: File,
        displayPath: String,
        flags: FileRuleFlags,
        kdocOptions: KDocOptions,
        styleOptions: StyleOptions,
        conventionOptions: ConventionOptions,
        activePatterns: List<CompiledForbiddenPattern>,
        lineScanner: LineLengthStreamScanner?,
        fileLengthScanner: FileLengthStreamScanner?,
        readerFactory: ((Path) -> Reader)?
    ): ParsedFileResult =
        openFileReader(file, readerFactory)
            .use { activeReader ->
                if (flags.needsTokenParse) {
                    CognitiveComplexityRule.analyzeAllRules(
                        reader = activeReader,
                        displayPath = displayPath,
                        scoreComplexity = flags.runComplexity,
                        checkUnusedImports = flags.runUnusedImports,
                        checkUnusedFunctions = flags.runUnusedFunctions,
                        kdocOptions = kdocOptions,
                        checkConstantOrder = flags.runConstantOrder,
                        checkNestedClassOrder = flags.runNestedClassOrder,
                        styleOptions = styleOptions,
                        conventionOptions = conventionOptions,
                        compiledPatterns = activePatterns
                    ) { chunk, offset, count ->
                        lineScanner?.feed(chunk, offset, count)
                        fileLengthScanner?.feed(chunk, offset, count)
                    }
                } else {
                    streamChunks(activeReader) { chunk, count ->
                        lineScanner?.feed(chunk, count)
                        fileLengthScanner?.feed(chunk, count)
                    }
                    EMPTY_PARSED_RESULT
                }
            }

    /**
     * Evaluates which lint rules apply to [displayPath] based on extension suffixes and exclusions.
     *
     * @param displayPath Relative display path.
     * @param request Active lint configuration.
     * @return [FileRuleFlags] controlling rule execution for [displayPath].
     */
    private fun resolveFileRuleFlags(displayPath: String, request: LintRequest): FileRuleFlags =
        FileRuleFlags(
            runComplexity = LintPathSupport.shouldRunRule(
                request.complexityEnabled,
                displayPath,
                request.complexitySuffixes
            ),
            runLineLength = LintPathSupport.shouldRunRule(
                request.lineLengthEnabled,
                displayPath,
                request.lineLengthSuffixes
            ),
            runFileLength = LintPathSupport.shouldRunFileLength(displayPath, request),
            runUnusedImports = LintPathSupport.shouldRunRule(
                request.unusedImportsEnabled,
                displayPath,
                request.unusedImportsSuffixes
            ),
            runUnusedFunctions = LintPathSupport.shouldRunRule(
                request.unusedFunctionsEnabled,
                displayPath,
                request.unusedFunctionsSuffixes
            ),
            runKDoc = LintPathSupport.shouldRunKDoc(displayPath, request),
            runConstantOrder = LintPathSupport.shouldRunRule(
                request.constantOrderEnabled,
                displayPath,
                request.constantOrderSuffixes
            ),
            runNestedClassOrder = LintPathSupport.shouldRunRule(
                request.nestedClassOrderEnabled,
                displayPath,
                request.nestedClassOrderSuffixes
            ),
            runStyle = LintPathSupport.shouldRunRule(request.styleEnabled, displayPath, request.styleSuffixes),
            runConventions = LintPathSupport.shouldRunRule(
                request.conventionsEnabled,
                displayPath,
                request.conventionsSuffixes
            )
        )

    /**
     * Opens a streaming UTF-8 [Reader] for [file], delegating to [readerFactory] if provided.
     *
     * @param file Source file to open.
     * @param readerFactory Optional custom [Reader] factory.
     * @return Open [Reader] positioned at the start of [file].
     */
    private fun openFileReader(file: File, readerFactory: ((Path) -> Reader)?): Reader =
        if (readerFactory != null)
            readerFactory(file.toPath())
        else
            FastUtf8Reader(FileInputStream(file))

    /**
     * Streams [reader] chunks into [onChunk] without token parsing when only line-length runs.
     *
     * @param reader Open source reader.
     * @param onChunk Callback invoked for each read character chunk.
     */
    private fun streamChunks(reader: Reader, onChunk: (CharArray, Int) -> Unit) {
        val buffer = REUSABLE_LINE_BUFFER.get()
        while (true) {
            val readCount = reader.read(buffer, 0, buffer.size)
            if (readCount <= 0)
                break
            onChunk(buffer, readCount)
        }
    }

    /**
     * Builds an empty [LintSummary] when no matching source files exist to analyze.
     *
     * @param startNanos Monotonic start timestamp from [System.nanoTime].
     * @return Zero-file [LintSummary].
     */
    private fun emptySummary(startNanos: Long): LintSummary =
        LintSummary(
            analyzedFiles = 0,
            complexityReports = emptyList(),
            lineLengthViolations = emptyList(),
            durationMillis = (System.nanoTime() - startNanos) / 1_000_000L
        )
}
