package devtools.linter.formatting

import devtools.linter.ConventionViolation
import devtools.linter.FunctionReport
import devtools.linter.LintSummary
import devtools.linter.StyleViolation
import java.util.TreeMap

enum class LintOutputFormat {
    GROUPED,
    FLAT,
    SUMMARY,
    JSON,
    COMPACT_JSON;

    companion object {
        /**
         * Parses a CLI or extension format option into a [LintOutputFormat] constant.
         *
         * @param raw User-supplied format string (`grouped`, `flat`, `summary`, `json`, or `compact-json`).
         * @return Matching [LintOutputFormat] value.
         */
        fun parse(raw: String): LintOutputFormat {
            val normalized = raw.trim()
                .lowercase()
            return when (normalized) {
                "grouped" -> GROUPED
                "flat" -> FLAT
                "summary" -> SUMMARY
                "json" -> JSON
                "compact-json" -> COMPACT_JSON
                else -> throw IllegalArgumentException(
                    "Unknown lint format '$raw'. Expected one of: grouped, flat, summary, json, compact-json."
                )
            }
        }
    }
}

object CompactLintReportFormatter {
    internal data class DynamicEntry(
        val line: Int,
        val rule: String,
        val detail: String,
        val report: FunctionReport? = null
    )

    internal class FileBucket {
        val staticLinesByRule: TreeMap<String, ArrayList<Int>> = TreeMap()
        val dynamicEntries: ArrayList<DynamicEntry> = ArrayList(4)
        var totalCount: Int = 0

        /**
         * Appends a line-only violation under [rule] at [line].
         *
         * @param rule Stable rule identifier.
         * @param line One-based line number of the violation.
         */
        fun addStaticLine(rule: String, line: Int) {
            val lines = staticLinesByRule.getOrPut(rule) { ArrayList(4) }
            lines.add(line)
            totalCount++
        }

        /**
         * Appends a violation carrying variable per-occurrence [detail].
         *
         * @param line One-based line number of the violation.
         * @param rule Stable rule identifier.
         * @param detail Concise violation detail text.
         * @param report Optional complexity report for `--explain` rendering.
         */
        fun addDynamic(
            line: Int,
            rule: String,
            detail: String,
            report: FunctionReport? = null
        ) {
            dynamicEntries.add(DynamicEntry(line = line, rule = rule, detail = detail, report = report))
            totalCount++
        }
    }

    internal class AggregatedReport(
        val byFile: TreeMap<String, FileBucket>,
        val countsByRule: LinkedHashMap<String, Int>,
        val customLegends: LinkedHashMap<String, String>,
        val totalViolations: Int
    )

    const val DEFAULT_SUMMARY_MAX_FILES: Int = 15

    internal val DYNAMIC_CONVENTION_RULES: Set<String> = setOf(
        "dto-one-class-per-file",
        "internal-visibility",
        "forbidden-path-prefix"
    )

    internal val STATIC_LINE_RULES: Set<String> = setOf(
        "chained-call-newline",
        "expression-body-newline",
        "explicit-return-type",
        "redundant-unit-return-type",
        "indentation",
        "immutable-val-getter",
        "mergeable-if-return",
        "consecutive-filter",
        "filter-not-null",
        "if-else-layout",
        "if-else-braces",
        "accessor-newline",
        "missing-package",
        "dto-nullable-default",
        "test-direct-mockk",
        "test-backtick-name",
        "test-display-name",
        "test-return-type",
        "test-mockk-extension"
    )

    private val RULE_LEGENDS: Map<String, String> = mapOf(
        "complexity" to "cognitive complexity exceeds threshold",
        "line-length" to "code line exceeds max length",
        "max-file-lines" to "file exceeds max code lines",
        "unused-import" to "remove unused or duplicate import",
        "unused-function" to "remove unreferenced function",
        "kdoc" to "add missing KDoc tags, remove KDoc from properties, and remove @see tags",
        "constant-order" to "move constants/companion to start of class",
        "nested-class-order" to "move nested classes to start of class",
        "if-else-layout" to "place if and else branches on separate lines",
        "if-else-braces" to "omit braces on single-line if/else branches",
        "accessor-newline" to "place get()/set() accessors on a new line",
        "expression-body-newline" to "start '= expression' on the following line",
        "explicit-return-type" to "declare an explicit return type on '= expression'",
        "redundant-unit-return-type" to "omit explicit ': Unit' return type (use a block body if needed)",
        "condition-operands" to "max 3 boolean operands in if/while; 1 per line past 3",
        "method-reference" to "use a callable/method reference instead of a lambda",
        "chained-call-newline" to "break chained calls after the first onto new lines",
        "indentation" to "indent with 4-space multiples and align block bodies and closing braces",
        "immutable-val-getter" to "replace get() depending only on immutable vals with a property initializer",
        "mergeable-if-return" to "merge consecutive if statements with identical returns",
        "consecutive-filter" to "merge consecutive .filter calls into a single predicate",
        "filter-not-null" to "replace .filter { it != null } / .map { it!! } with filterNotNull() or mapNotNull",
        "functional-interface" to "use 'fun interface' for single-function interfaces and " +
            "plain 'interface' when multiple functions are declared",
        "same-module-extension" to "move same-module extension into the target class " +
            "or a collaborating class",
        "missing-package" to "declare a package header",
        "forbidden-path-prefix" to "omit forbidden package prefix directory from path",
        "dto-nullable-default" to "remove '= null' default on nullable DTO property",
        "dto-one-class-per-file" to "declare at most one DTO class per file",
        "internal-visibility" to "mark top-level declaration as internal",
        "test-backtick-name" to "use a backtick sentence name on @Test",
        "test-display-name" to "annotate @Test and @Nested with @DisplayName",
        "test-return-type" to "do not declare a return type on @Test methods",
        "test-mockk-extension" to "annotate test class with @ExtendWith(MockKExtension::class)",
        "test-direct-mockk" to "use a *MockKBuilder instead of calling mockk() directly"
    )

    /**
     * Filters [summary] to keep only categories or granular rule IDs listed in [rawFilters].
     *
     * @param summary Complete lint summary produced by the engine.
     * @param rawFilters Raw `--rules` CLI arguments (comma-separated or repeated).
     * @return Original [summary] when filters are empty, or a filtered [LintSummary].
     */
    fun filterSummaryByRules(summary: LintSummary, rawFilters: List<String>): LintSummary {
        val filters = rawFilters.flatMap { raw -> raw.split(',') }
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map(String::lowercase)
            .toSet()
        if (filters.isEmpty())
            return summary

        return LintSummary(
            analyzedFiles = summary.analyzedFiles,
            complexityReports = filterCategory(summary.complexityReports, filters, "complexity"),
            lineLengthViolations = filterCategory(
                summary.lineLengthViolations,
                filters,
                "line-length",
                "linelength"
            ),
            fileLengthViolations = filterCategory(
                summary.fileLengthViolations,
                filters,
                "max-file-lines",
                "max_file_lines",
                "file-length",
                "filelength"
            ),
            unusedImports = filterCategory(
                summary.unusedImports,
                filters,
                "unused-import",
                "unused-imports",
                "unusedimports"
            ),
            unusedFunctions = filterCategory(
                summary.unusedFunctions,
                filters,
                "unused-function",
                "unused-functions",
                "unusedfunctions"
            ),
            kdocViolations = filterCategory(summary.kdocViolations, filters, "kdoc"),
            constantOrderViolations = filterCategory(
                summary.constantOrderViolations,
                filters,
                "constant-order",
                "constantorder"
            ),
            nestedClassOrderViolations = filterCategory(
                summary.nestedClassOrderViolations,
                filters,
                "nested-class-order",
                "nestedclassorder"
            ),
            styleViolations = filterNamedViolations(
                items = summary.styleViolations,
                filters = filters,
                ruleSelector = StyleViolation::rule,
                "style"
            ),
            conventionViolations = filterNamedViolations(
                items = summary.conventionViolations,
                filters = filters,
                ruleSelector = ConventionViolation::rule,
                "conventions",
                "convention"
            ),
            durationMillis = summary.durationMillis
        )
    }

    /**
     * Renders [summary] grouped by file with collapsed line numbers and a rule legend footer.
     *
     * @param summary Lint summary to render.
     * @param maxComplexity Configured maximum cognitive complexity threshold.
     * @param maxLength Configured maximum code characters per line.
     * @param showAll When true, prints analyzed complexity metrics even when there are no violations.
     * @param explain When true, prints cognitive complexity increment breakdowns.
     * @param maxFiles Maximum number of affected files to print (`0` for unlimited).
     * @return Compact grouped multi-line text report.
     */
    fun formatGroupedText(
        summary: LintSummary,
        maxComplexity: Int,
        maxLength: Int,
        showAll: Boolean,
        explain: Boolean,
        maxFiles: Int = 0
    ): String {
        val aggregated = CompactLintReportAggregator.buildAggregatedReport(summary, maxComplexity, maxLength)
        val builder = StringBuilder()
        if (aggregated.totalViolations == 0) {
            builder.append(
                "OK: 0 violations in ${summary.analyzedFiles} file(s) (${summary.durationMillis} ms)"
            )
            appendCleanComplexityDetails(builder, summary.complexityReports, maxComplexity, showAll, explain)
            return builder.toString()
        }

        appendGroupedSummaryLine(builder, summary, aggregated)
        appendGroupedFileSections(builder, aggregated, explain, maxFiles)
        appendRulesLegend(builder, aggregated)
        return builder.toString()
    }

    /**
     * Renders high-level rule counts and the most-affected files without line-level details.
     *
     * @param summary Lint summary to summarize.
     * @param maxComplexity Configured maximum cognitive complexity threshold.
     * @param maxFiles Maximum number of top files to list (`0` for unlimited).
     * @return Compact summary report.
     */
    fun formatSummaryText(
        summary: LintSummary,
        maxComplexity: Int,
        maxFiles: Int = DEFAULT_SUMMARY_MAX_FILES
    ): String {
        val aggregated = CompactLintReportAggregator.buildAggregatedReport(summary, maxComplexity, maxLength = 0)
        if (aggregated.totalViolations == 0)
            return "OK: 0 violations in ${summary.analyzedFiles} file(s) (${summary.durationMillis} ms)"

        val builder = StringBuilder()
        builder.append(
            "SUMMARY: ${aggregated.totalViolations} violation(s) in " +
                "${aggregated.byFile.size}/${summary.analyzedFiles} file(s) (${summary.durationMillis} ms)\n"
        )
        for ((rule, count) in sortedRuleCounts(aggregated.countsByRule))
            builder.append("  $rule: $count\n")

        builder.append("\nTop files:")
        val sortedFiles = aggregated.byFile.entries.sortedWith(
            compareByDescending<Map.Entry<String, FileBucket>> { it.value.totalCount }
                .thenBy(Map.Entry<String, FileBucket>::key)
        )
        val shown = limitEntries(sortedFiles, maxFiles)
        for ((path, bucket) in shown)
            builder.append("\n  %3d  %s".format(bucket.totalCount, path))

        if (maxFiles > 0 && sortedFiles.size > maxFiles) {
            val remaining = sortedFiles.size - maxFiles
            builder.append("\n... and $remaining more file(s) (use --max-files=0 to show all)")
        }
        return builder.toString()
    }

    /**
     * Renders [summary] as minified single-line JSON grouped by file and rule ID.
     *
     * @param summary Lint summary to serialize.
     * @param maxComplexity Configured maximum cognitive complexity threshold.
     * @param maxLength Configured maximum code characters per line.
     * @param maxFiles Maximum number of affected files to include (`0` for unlimited).
     * @return Minified single-line JSON string.
     */
    fun formatCompactJson(
        summary: LintSummary,
        maxComplexity: Int,
        maxLength: Int,
        maxFiles: Int = 0
    ): String {
        val aggregated = CompactLintReportAggregator.buildAggregatedReport(summary, maxComplexity, maxLength)
        val builder = StringBuilder()
        builder.append("{\"analyzedFiles\":${summary.analyzedFiles}")
        builder.append(",\"durationMillis\":${summary.durationMillis}")
        builder.append(",\"totalViolations\":${aggregated.totalViolations}")
        builder.append(",\"affectedFiles\":${aggregated.byFile.size}")
        CompactLintReportAggregator.appendCompactCountsJson(builder, aggregated.countsByRule)
        CompactLintReportAggregator.appendCompactByFileJson(builder, aggregated.byFile, maxFiles)
        CompactLintReportAggregator.appendCompactRulesJson(builder, aggregated)
        builder.append('}')
        return builder.toString()
    }

    /**
     * Returns [items] unchanged when any alias in [aliases] is active, or an empty list otherwise.
     *
     * @param items Category violations from the summary.
     * @param filters Normalized lowercase `--rules` filter set.
     * @param aliases Category names/aliases enabling [items].
     * @return Full [items] list on match, or empty list otherwise.
     */
    private fun <T> filterCategory(
        items: List<T>,
        filters: Set<String>,
        vararg aliases: String
    ): List<T> {
        for (alias in aliases) {
            if (alias in filters)
                return items
        }
        return emptyList()
    }

    /**
     * Filters [items] by category aliases or individual rule IDs extracted via [ruleSelector].
     *
     * @param items Style or convention violations.
     * @param filters Normalized lowercase `--rules` filter set.
     * @param ruleSelector Extracts the rule ID from each item.
     * @param categoryAliases Category names enabling every item in [items].
     * @return Matching items from [items].
     */
    private fun <T> filterNamedViolations(
        items: List<T>,
        filters: Set<String>,
        ruleSelector: (T) -> String,
        vararg categoryAliases: String
    ): List<T> {
        for (alias in categoryAliases) {
            if (alias in filters)
                return items
        }
        return items.filter { item ->
            val ruleId = ruleSelector(item)
                .lowercase()
            ruleId in filters
        }
    }

    /**
     * Appends complexity metrics for clean runs when `--all` is requested.
     *
     * @param builder Output text buffer.
     * @param reports Analyzed function reports.
     * @param maxComplexity Configured complexity threshold.
     * @param showAll Whether to emit non-violating function complexities.
     * @param explain Whether to append increment explanations.
     */
    private fun appendCleanComplexityDetails(
        builder: StringBuilder,
        reports: List<FunctionReport>,
        maxComplexity: Int,
        showAll: Boolean,
        explain: Boolean
    ) {
        if (!showAll || reports.isEmpty())
            return
        builder.append('\n')
        for (report in reports) {
            builder.append(
                "\n${report.path}:${report.line}: ${report.name} = ${report.complexity} [OK, limit $maxComplexity]"
            )
            if (explain) {
                builder.append('\n')
                LintReportFormatter.appendExplainLines(builder, report)
            }
        }
    }

    /**
     * Appends the single-line `SUMMARY:` header with violation, file, timing, and rule counts.
     *
     * @param builder Output text buffer.
     * @param summary Original lint summary metadata.
     * @param aggregated Aggregated violation buckets and rule counts.
     */
    private fun appendGroupedSummaryLine(
        builder: StringBuilder,
        summary: LintSummary,
        aggregated: AggregatedReport
    ) {
        builder.append(
            "SUMMARY: ${aggregated.totalViolations} violation(s) in " +
                "${aggregated.byFile.size}/${summary.analyzedFiles} file(s) " +
                "(${summary.durationMillis} ms) | "
        )
        val sortedRules = sortedRuleCounts(aggregated.countsByRule)
        for (index in sortedRules.indices) {
            if (index > 0)
                builder.append(", ")
            val (rule, count) = sortedRules[index]
            builder.append("$rule=$count")
        }
        builder.append('\n')
    }

    /**
     * Appends per-file violation sections to [builder], optionally truncating after [maxFiles].
     *
     * @param builder Output text buffer.
     * @param aggregated Aggregated violation buckets.
     * @param explain Whether to include complexity increment explanations.
     * @param maxFiles Maximum file sections to include (`0` for unlimited).
     */
    private fun appendGroupedFileSections(
        builder: StringBuilder,
        aggregated: AggregatedReport,
        explain: Boolean,
        maxFiles: Int
    ) {
        var emitted = 0
        for ((path, bucket) in aggregated.byFile) {
            if (maxFiles > 0 && emitted >= maxFiles)
                break
            emitted++
            builder.append('\n')
            builder.append(path)
            builder.append('\n')
            appendFileBucketLines(builder, bucket, explain)
        }
        if (maxFiles > 0 && aggregated.byFile.size > maxFiles) {
            val remaining = aggregated.byFile.size - maxFiles
            builder.append("\n... and $remaining more file(s) (use --max-files=0 to show all)\n")
        }
    }

    /**
     * Appends collapsed static-rule lines and sorted dynamic entries for a single [bucket].
     *
     * @param builder Output text buffer.
     * @param bucket File-scoped violations container.
     * @param explain Whether to emit complexity increment breakdowns.
     */
    private fun appendFileBucketLines(
        builder: StringBuilder,
        bucket: FileBucket,
        explain: Boolean
    ) {
        for ((rule, rawLines) in bucket.staticLinesByRule) {
            builder.append("  ")
            builder.append(rule)
            builder.append(": ")
            appendFormattedLineList(builder, rawLines)
            builder.append('\n')
        }
        val sortedDynamic = bucket.dynamicEntries.sortedWith(
            compareBy(DynamicEntry::line, DynamicEntry::rule)
        )
        for (entry in sortedDynamic) {
            builder.append("  L${entry.line} ${entry.rule}: ${entry.detail}\n")
            if (explain && entry.report != null)
                LintReportFormatter.appendExplainLines(builder, entry.report)
        }
    }

    /**
     * Appends deduplicated sorted line numbers formatted as `L10, 22, 35`.
     *
     * @param builder Output text buffer.
     * @param rawLines Unsorted line numbers for one static rule in one file.
     */
    private fun appendFormattedLineList(builder: StringBuilder, rawLines: List<Int>) {
        val sorted = rawLines.distinct()
            .sorted()
        builder.append('L')
        for (index in sorted.indices) {
            if (index > 0)
                builder.append(", ")
            builder.append(sorted[index])
        }
    }

    /**
     * Appends the `RULES:` legend footer describing every active rule observed in [aggregated].
     *
     * @param builder Output text buffer.
     * @param aggregated Aggregated violation buckets and rule counts.
     */
    private fun appendRulesLegend(builder: StringBuilder, aggregated: AggregatedReport) {
        val sortedRules = aggregated.countsByRule.keys.sorted()
        if (sortedRules.isEmpty())
            return
        builder.append("\nRULES:")
        for (rule in sortedRules) {
            val legend = legendForRule(rule, aggregated.customLegends) ?: continue
            builder.append("\n  $rule: $legend")
        }
    }

    /**
     * Resolves the concise legend text for [rule] from built-in or custom legends.
     *
     * @param rule Stable rule identifier.
     * @param customLegends Custom remediation strings collected from `conventions.forbid(...)`.
     * @return Concise legend string, or null if none is registered.
     */
    internal fun legendForRule(rule: String, customLegends: Map<String, String>): String? =
        RULE_LEGENDS[rule] ?: customLegends[rule]

    /**
     * Returns rule count entries sorted descending by count then alphabetically by rule ID.
     *
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @return Sorted list of rule-to-count entries.
     */
    internal fun sortedRuleCounts(countsByRule: Map<String, Int>): List<Map.Entry<String, Int>> =
        countsByRule.entries.sortedWith(
            compareByDescending(Map.Entry<String, Int>::value)
                .thenBy(Map.Entry<String, Int>::key)
        )

    /**
     * Truncates [entries] to [maxFiles] elements when [maxFiles] is positive.
     *
     * @param entries Ordered entries to display.
     * @param maxFiles Upper bound on items (`0` for unlimited).
     * @return Full or prefix sublist of [entries].
     */
    private fun <T> limitEntries(entries: List<T>, maxFiles: Int): List<T> =
        if (maxFiles > 0 && entries.size > maxFiles)
            entries.subList(0, maxFiles)
        else
            entries

}
