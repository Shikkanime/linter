package devtools.linter.formatting
import devtools.linter.ConstantOrderViolation
import devtools.linter.ConventionViolation
import devtools.linter.FileLengthViolation
import devtools.linter.FunctionReport
import devtools.linter.KDocViolation
import devtools.linter.LineLengthViolation
import devtools.linter.LintSummary
import devtools.linter.NestedClassOrderViolation
import devtools.linter.StyleViolation
import devtools.linter.UnusedFunctionViolation
import devtools.linter.UnusedImportViolation
import java.util.TreeMap

internal object CompactLintReportAggregator {
    /**
     * Aggregates all violations from [summary] into per-file buckets and per-rule totals.
     *
     * @param summary Raw or filtered [LintSummary].
     * @param maxComplexity Configured maximum cognitive complexity threshold.
     * @param maxLength Configured maximum line length threshold.
     * @return Populated [CompactLintReportFormatter.AggregatedReport] ready for rendering.
     */
    fun buildAggregatedReport(
        summary: LintSummary,
        maxComplexity: Int,
        maxLength: Int
    ): CompactLintReportFormatter.AggregatedReport {
        val byFile = TreeMap<String, CompactLintReportFormatter.FileBucket>()
        val countsByRule = LinkedHashMap<String, Int>()
        val customLegends = LinkedHashMap<String, String>()
        var totalViolations = 0

        totalViolations += collectComplexity(byFile, countsByRule, summary.complexityReports, maxComplexity)
        totalViolations += collectLineLength(byFile, countsByRule, summary.lineLengthViolations, maxLength)
        totalViolations += collectFileLength(byFile, countsByRule, summary.fileLengthViolations)
        totalViolations += collectUnusedImports(byFile, countsByRule, summary.unusedImports)
        totalViolations += collectUnusedFunctions(byFile, countsByRule, summary.unusedFunctions)
        totalViolations += collectKDoc(byFile, countsByRule, summary.kdocViolations)
        totalViolations += collectConstantOrder(byFile, countsByRule, summary.constantOrderViolations)
        totalViolations += collectNestedOrder(byFile, countsByRule, summary.nestedClassOrderViolations)
        totalViolations += collectStyle(byFile, countsByRule, summary.styleViolations)
        totalViolations += collectConventions(
            byFile,
            countsByRule,
            customLegends,
            summary.conventionViolations
        )

        return CompactLintReportFormatter.AggregatedReport(byFile, countsByRule, customLegends, totalViolations)
    }

    /**
     * Adds over-threshold complexity reports to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param reports All analyzed function reports.
     * @param maxComplexity Configured maximum cognitive complexity threshold.
     * @return Count of over-threshold complexity violations added.
     */
    private fun collectComplexity(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        reports: List<FunctionReport>,
        maxComplexity: Int
    ): Int {
        var added = 0
        for (report in reports) {
            if (report.complexity <= maxComplexity)
                continue
            byFile.getOrPut(report.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(
                    line = report.line,
                    rule = "complexity",
                    detail = "${report.name} = ${report.complexity}/$maxComplexity",
                    report = report
                )
            countsByRule["complexity"] = (countsByRule["complexity"] ?: 0) + 1
            added++
        }
        return added
    }

    /**
     * Adds line-length violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected line-length violations.
     * @param maxLength Configured maximum line length threshold.
     * @return Number of violations recorded.
     */
    private fun collectLineLength(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<LineLengthViolation>,
        maxLength: Int
    ): Int {
        for (violation in violations) {
            val detail = if (maxLength > 0)
                "${violation.length}/$maxLength chars"
            else
                "${violation.length} chars"
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(violation.line, "line-length", detail)
            countsByRule["line-length"] = (countsByRule["line-length"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds file-length violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected file-length violations.
     * @return Number of violations recorded.
     */
    private fun collectFileLength(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<FileLengthViolation>
    ): Int {
        for (violation in violations) {
            val unitLabel = if (violation.codeLinesOnly)
                "code lines"
            else
                "lines"
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(
                    1,
                    "max-file-lines",
                    "${violation.lineCount} $unitLabel (max ${violation.maxLines})"
                )
            countsByRule["max-file-lines"] = (countsByRule["max-file-lines"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds unused-import violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected unused-import violations.
     * @return Number of violations recorded.
     */
    private fun collectUnusedImports(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<UnusedImportViolation>
    ): Int {
        for (violation in violations) {
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(violation.line, "unused-import", violation.importPath)
            countsByRule["unused-import"] = (countsByRule["unused-import"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds unused-function violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected unused-function violations.
     * @return Number of violations recorded.
     */
    private fun collectUnusedFunctions(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<UnusedFunctionViolation>
    ): Int {
        for (violation in violations) {
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(
                    violation.line,
                    "unused-function",
                    "${violation.visibility} ${violation.name}"
                )
            countsByRule["unused-function"] = (countsByRule["unused-function"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds compressed KDoc violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected KDoc violations.
     * @return Number of violations recorded.
     */
    private fun collectKDoc(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<KDocViolation>
    ): Int {
        for (violation in violations) {
            val detail = violation.missing.joinToString(", ", transform = ::compressKDocItem)
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(violation.line, "kdoc", detail)
            countsByRule["kdoc"] = (countsByRule["kdoc"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Strips verbose boilerplate prefixes from a single KDoc violation item.
     *
     * @param item Raw missing/forbidden KDoc tag message.
     * @return Concise KDoc issue description.
     */
    private fun compressKDocItem(item: String): String =
        when {
            item.startsWith("missing ") -> item.removePrefix("missing ")
            item.startsWith("KDoc is ") -> item.removePrefix("KDoc is ")
            item == "forbidden @see tag" -> "forbidden @see"
            else -> item
        }

    /**
     * Adds constant-order violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected constant-order violations.
     * @return Number of violations recorded.
     */
    private fun collectConstantOrder(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<ConstantOrderViolation>
    ): Int {
        for (violation in violations) {
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(
                    violation.line,
                    "constant-order",
                    "${violation.memberName} in ${violation.containerName}"
                )
            countsByRule["constant-order"] = (countsByRule["constant-order"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds nested-class-order violations to [byFile] and returns how many violations were added.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected nested-class-order violations.
     * @return Number of violations recorded.
     */
    private fun collectNestedOrder(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<NestedClassOrderViolation>
    ): Int {
        for (violation in violations) {
            byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
                .addDynamic(
                    violation.line,
                    "nested-class-order",
                    "${violation.nestedClassName} in ${violation.containerName}"
                )
            countsByRule["nested-class-order"] = (countsByRule["nested-class-order"] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds style violations to [byFile], collapsing static rules onto line lists.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param violations All detected style violations.
     * @return Number of violations recorded.
     */
    private fun collectStyle(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        violations: List<StyleViolation>
    ): Int {
        for (violation in violations) {
            val bucket = byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
            if (violation.rule in CompactLintReportFormatter.STATIC_LINE_RULES)
                bucket.addStaticLine(violation.rule, violation.line)
            else if (violation.rule == "method-reference")
                bucket.addDynamic(
                    violation.line,
                    violation.rule,
                    extractSingleQuoted(violation.message) ?: violation.message
                )
            else
                bucket.addDynamic(violation.line, violation.rule, violation.message)
            countsByRule[violation.rule] = (countsByRule[violation.rule] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Adds convention violations to [byFile], collapsing static/custom-forbid rules onto line lists.
     *
     * @param byFile Map from file path to mutable [CompactLintReportFormatter.FileBucket].
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     * @param customLegends Map recording remediation messages for user-configured `forbid(...)` rules.
     * @param violations All detected convention violations.
     * @return Number of violations recorded.
     */
    private fun collectConventions(
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        countsByRule: LinkedHashMap<String, Int>,
        customLegends: LinkedHashMap<String, String>,
        violations: List<ConventionViolation>
    ): Int {
        for (violation in violations) {
            val bucket = byFile.getOrPut(violation.path) { CompactLintReportFormatter.FileBucket() }
            if (violation.rule in CompactLintReportFormatter.STATIC_LINE_RULES) {
                bucket.addStaticLine(violation.rule, violation.line)
            } else if (violation.rule in CompactLintReportFormatter.DYNAMIC_CONVENTION_RULES) {
                val detail = extractSingleQuoted(violation.message) ?: violation.message
                bucket.addDynamic(violation.line, violation.rule, detail)
            } else {
                bucket.addStaticLine(violation.rule, violation.line)
                customLegends.putIfAbsent(violation.rule, violation.message)
            }
            countsByRule[violation.rule] = (countsByRule[violation.rule] ?: 0) + 1
        }
        return violations.size
    }

    /**
     * Extracts the first single-quoted token from [message], or returns null if none is present.
     *
     * @param message Violation message text.
     * @return Quoted substring without surrounding quotes, or null.
     */
    private fun extractSingleQuoted(message: String): String? {
        val first = message.indexOf('\'')
        if (first < 0)
            return null
        val second = message.indexOf('\'', startIndex = first + 1)
        if (second <= first)
            return null
        return message.substring(first + 1, second)
    }

    /**
     * Appends `"counts":{...}` object to a compact JSON report buffer.
     *
     * @param builder Output JSON buffer.
     * @param countsByRule Cumulative violation counts keyed by rule ID.
     */
    fun appendCompactCountsJson(
        builder: StringBuilder,
        countsByRule: Map<String, Int>
    ) {
        builder.append(",\"counts\":{")
        val sorted = CompactLintReportFormatter.sortedRuleCounts(countsByRule)
        for (index in sorted.indices) {
            if (index > 0)
                builder.append(',')
            val (rule, count) = sorted[index]
            builder.append(LintReportFormatter.jsonString(rule))
            builder.append(':')
            builder.append(count)
        }
        builder.append('}')
    }

    /**
     * Appends `"byFile":{...}` map grouping line numbers and dynamic details under each path.
     *
     * @param builder Output JSON buffer.
     * @param byFile Map from file display path to [CompactLintReportFormatter.FileBucket].
     * @param maxFiles Maximum affected files to include (`0` for unlimited).
     */
    fun appendCompactByFileJson(
        builder: StringBuilder,
        byFile: TreeMap<String, CompactLintReportFormatter.FileBucket>,
        maxFiles: Int
    ) {
        builder.append(",\"byFile\":{")
        var emitted = 0
        for ((path, bucket) in byFile) {
            if (maxFiles > 0 && emitted >= maxFiles)
                break
            if (emitted > 0)
                builder.append(',')
            emitted++
            builder.append(LintReportFormatter.jsonString(path))
            builder.append(':')
            appendBucketJson(builder, bucket)
        }
        builder.append('}')
    }

    /**
     * Serializes one [CompactLintReportFormatter.FileBucket] as `{"rule":[lines],"dynamic":[[line,"detail"]]}`.
     *
     * @param builder Output JSON buffer.
     * @param bucket File-scoped violations container.
     */
    private fun appendBucketJson(
        builder: StringBuilder,
        bucket: CompactLintReportFormatter.FileBucket
    ) {
        val dynamicByRule = LinkedHashMap<String, ArrayList<CompactLintReportFormatter.DynamicEntry>>()
        val sortedDynamic = bucket.dynamicEntries.sortedWith(
            compareBy(CompactLintReportFormatter.DynamicEntry::line, CompactLintReportFormatter.DynamicEntry::rule)
        )
        for (entry in sortedDynamic) {
            dynamicByRule.getOrPut(entry.rule) { ArrayList(2) }
                .add(entry)
        }

        val allRules = LinkedHashSet<String>(
            bucket.staticLinesByRule.size + dynamicByRule.size
        )
        allRules.addAll(bucket.staticLinesByRule.keys)
        allRules.addAll(dynamicByRule.keys)

        builder.append('{')
        val sortedRules = allRules.sorted()
        for (ruleIndex in sortedRules.indices) {
            if (ruleIndex > 0)
                builder.append(',')
            val rule = sortedRules[ruleIndex]
            builder.append(LintReportFormatter.jsonString(rule))
            builder.append(':')
            val staticLines = bucket.staticLinesByRule[rule]
            if (staticLines != null)
                appendIntArrayJson(builder, staticLines)
            else
                appendDynamicArrayJson(builder, dynamicByRule[rule].orEmpty())
        }
        builder.append('}')
    }

    /**
     * Serializes a deduplicated sorted integer array of line numbers into [builder].
     *
     * @param builder Output JSON buffer.
     * @param rawLines Line numbers for one static rule in one file.
     */
    private fun appendIntArrayJson(builder: StringBuilder, rawLines: List<Int>) {
        val sorted = rawLines.distinct()
            .sorted()
        builder.append('[')
        for (index in sorted.indices) {
            if (index > 0)
                builder.append(',')
            builder.append(sorted[index])
        }
        builder.append(']')
    }

    /**
     * Serializes dynamic `[line,"detail"]` pairs for one rule in one file into [builder].
     *
     * @param builder Output JSON buffer.
     * @param entries Ordered dynamic entries sharing a rule ID.
     */
    private fun appendDynamicArrayJson(
        builder: StringBuilder,
        entries: List<CompactLintReportFormatter.DynamicEntry>
    ) {
        builder.append('[')
        for (index in entries.indices) {
            if (index > 0)
                builder.append(',')
            val entry = entries[index]
            builder.append('[')
            builder.append(entry.line)
            builder.append(',')
            builder.append(LintReportFormatter.jsonString(entry.detail))
            builder.append(']')
        }
        builder.append(']')
    }

    /**
     * Appends `"rules":{...}` mapping every active rule ID to its concise legend.
     *
     * @param builder Output JSON buffer.
     * @param aggregated Aggregated report metadata.
     */
    fun appendCompactRulesJson(
        builder: StringBuilder,
        aggregated: CompactLintReportFormatter.AggregatedReport
    ) {
        builder.append(",\"rules\":{")
        val sortedRules = aggregated.countsByRule.keys.sorted()
        var written = 0
        for (rule in sortedRules) {
            val legend = CompactLintReportFormatter.legendForRule(rule, aggregated.customLegends) ?: continue
            if (written > 0)
                builder.append(',')
            written++
            builder.append(LintReportFormatter.jsonString(rule))
            builder.append(':')
            builder.append(LintReportFormatter.jsonString(legend))
        }
        builder.append('}')
    }
}
