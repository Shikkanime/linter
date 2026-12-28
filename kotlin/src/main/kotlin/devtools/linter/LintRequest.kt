package devtools.linter

data class LintRequest(
    val complexityEnabled: Boolean = true,
    val complexitySuffixes: Set<String> = LinterDefaults.COMPLEXITY_SUFFIXES,
    val lineLengthEnabled: Boolean = true,
    val lineLengthSuffixes: Set<String> = LinterDefaults.LINE_LENGTH_SUFFIXES,
    val maxLineLength: Int = LinterDefaults.MAX_LINE_LENGTH,
    val fileLengthEnabled: Boolean = true,
    val maxFileLines: Int = LinterDefaults.MAX_FILE_LINES,
    val fileLengthIgnoreComments: Boolean = true,
    val fileLengthIgnoreBlankLines: Boolean = true,
    val fileLengthExcludeTestFiles: Boolean = true,
    val fileLengthExcludedPaths: Set<String> = emptySet(),
    val fileLengthSuffixes: Set<String> = LinterDefaults.FILE_LENGTH_SUFFIXES,
    val unusedImportsEnabled: Boolean = true,
    val unusedImportsSuffixes: Set<String> = LinterDefaults.UNUSED_IMPORT_SUFFIXES,
    val unusedFunctionsEnabled: Boolean = true,
    val unusedFunctionsSuffixes: Set<String> = LinterDefaults.UNUSED_FUNCTION_SUFFIXES,
    val checkPublicFunctions: Boolean = true,
    val unusedFunctionExcludedPaths: Set<String> = emptySet(),
    val kdocEnabled: Boolean = true,
    val kdocIncludePrivate: Boolean = true,
    val kdocRequireReturn: Boolean = true,
    val kdocRequireReturnForUnit: Boolean = false,
    val kdocForbidSee: Boolean = true,
    val kdocForbidOnProperties: Boolean = true,
    val kdocExcludeTestFiles: Boolean = true,
    val kdocSuffixes: Set<String> = LinterDefaults.KDOC_SUFFIXES,
    val constantOrderEnabled: Boolean = true,
    val constantOrderSuffixes: Set<String> = LinterDefaults.CONSTANT_ORDER_SUFFIXES,
    val nestedClassOrderEnabled: Boolean = true,
    val nestedClassOrderSuffixes: Set<String> = LinterDefaults.NESTED_CLASS_ORDER_SUFFIXES,
    val styleEnabled: Boolean = true,
    val styleIfElseLayout: Boolean = true,
    val styleIfElseBraces: Boolean = true,
    val styleAccessorNewLine: Boolean = true,
    val styleExpressionBodyNewLine: Boolean = true,
    val styleExplicitReturnType: Boolean = true,
    val styleRedundantUnitReturnType: Boolean = true,
    val styleMethodReference: Boolean = true,
    val styleChainedCallNewLine: Boolean = true,
    val styleIndentation: Boolean = true,
    val styleImmutableValGetter: Boolean = true,
    val styleMergeableIfReturn: Boolean = true,
    val styleConsecutiveFilter: Boolean = true,
    val styleFilterNotNull: Boolean = true,
    val styleFunctionalInterface: Boolean = true,
    val styleSameModuleExtension: Boolean = true,
    val styleMaxConditionOperands: Int = LinterDefaults.MAX_CONDITION_OPERANDS,
    val styleSuffixes: Set<String> = LinterDefaults.STYLE_SUFFIXES,
    val conventionsEnabled: Boolean = true,
    val conventionsRequirePackage: Boolean = true,
    val conventionsForbiddenPathSegments: Set<String> = emptySet(),
    val conventionsDtoPathMarkers: Set<String> = LinterDefaults.DTO_PATH_MARKERS,
    val conventionsForbidDtoNullableDefaults: Boolean = true,
    val conventionsOneDtoClassPerFile: Boolean = true,
    val conventionsInternalPaths: Set<String> = emptySet(),
    val conventionsRequireBacktickTestNames: Boolean = true,
    val conventionsRequireDisplayName: Boolean = true,
    val conventionsRequireMockKExtension: Boolean = true,
    val conventionsForbidDirectMockK: Boolean = true,
    val conventionsForbidTestReturnType: Boolean = true,
    val conventionsForbiddenPatterns: List<ForbiddenPatternSpec> = emptyList(),
    val conventionsSuffixes: Set<String> = LinterDefaults.CONVENTIONS_SUFFIXES,
    val excludedDirectories: Set<String> = LinterDefaults.EXCLUDED_DIRECTORIES
) {
    companion object {
        /**
         * Returns a [LintRequest] with every lint rule disabled so single-rule tasks can opt in
         * to one rule selectively.
         *
         * @param excludedDirectories Directory names skipped during file discovery.
         * @return [LintRequest] with all rules disabled.
         */
        fun none(
            excludedDirectories: Set<String> = LinterDefaults.EXCLUDED_DIRECTORIES
        ): LintRequest =
            LintRequest(
                complexityEnabled = false,
                lineLengthEnabled = false,
                fileLengthEnabled = false,
                unusedImportsEnabled = false,
                unusedFunctionsEnabled = false,
                kdocEnabled = false,
                constantOrderEnabled = false,
                nestedClassOrderEnabled = false,
                styleEnabled = false,
                conventionsEnabled = false,
                excludedDirectories = excludedDirectories
            )
    }
}
