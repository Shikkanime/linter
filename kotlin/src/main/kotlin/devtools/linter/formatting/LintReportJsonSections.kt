package devtools.linter.formatting

import devtools.linter.ConstantOrderViolation
import devtools.linter.ConventionViolation
import devtools.linter.FileLengthViolation
import devtools.linter.FunctionReport
import devtools.linter.Increment
import devtools.linter.KDocViolation
import devtools.linter.LineLengthViolation
import devtools.linter.NestedClassOrderViolation
import devtools.linter.StyleViolation
import devtools.linter.UnusedFunctionViolation
import devtools.linter.UnusedImportViolation

/**
 * Appends JSON elements for [functions] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param functions Function complexity reports to serialize.
 * @param maxComplexity Configured complexity limit.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendFunctionsJson(
    builder: StringBuilder,
    functions: List<FunctionReport>,
    maxComplexity: Int,
    indent: String
) {
    if (functions.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    functions.forEachIndexed { index, report ->
        val exceeds = report.complexity > maxComplexity
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(report.path)},\n")
        builder.append("$fieldIndent\"name\": ${jsonString(report.name)},\n")
        builder.append("$fieldIndent\"line\": ${report.line},\n")
        builder.append("$fieldIndent\"complexity\": ${report.complexity},\n")
        builder.append("$fieldIndent\"exceedsLimit\": $exceeds,\n")
        builder.append("$fieldIndent\"increments\": [")
        appendIncrementsJson(builder, report.increments, fieldIndent)
        builder.append("]\n$itemIndent}")
        if (index < functions.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for complexity [increments] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param increments Increments belonging to one function report.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendIncrementsJson(
    builder: StringBuilder,
    increments: List<Increment>,
    indent: String
) {
    if (increments.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    increments.forEachIndexed { index, increment ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"line\": ${increment.line},\n")
        builder.append("$fieldIndent\"reason\": ${jsonString(increment.reason)},\n")
        builder.append("$fieldIndent\"base\": ${increment.base},\n")
        builder.append("$fieldIndent\"nesting\": ${increment.nesting},\n")
        builder.append("$fieldIndent\"total\": ${increment.total}\n")
        builder.append("$itemIndent}")
        if (index < increments.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for line-length [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendLineLengthViolationsJson(
    builder: StringBuilder,
    violations: List<LineLengthViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"line\": ${violation.line},\n")
        builder.append("$fieldIndent\"length\": ${violation.length},\n")
        builder.append("$fieldIndent\"content\": ${jsonString(violation.content)}\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for file-length [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendFileLengthViolationsJson(
    builder: StringBuilder,
    violations: List<FileLengthViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"lineCount\": ${violation.lineCount},\n")
        builder.append("$fieldIndent\"maxLines\": ${violation.maxLines},\n")
        builder.append("$fieldIndent\"codeLinesOnly\": ${violation.codeLinesOnly}\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for unused-import [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendUnusedImportsJson(
    builder: StringBuilder,
    violations: List<UnusedImportViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"line\": ${violation.line},\n")
        builder.append("$fieldIndent\"importPath\": ${jsonString(violation.importPath)}\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for unused-function [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendUnusedFunctionsJson(
    builder: StringBuilder,
    violations: List<UnusedFunctionViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"name\": ${jsonString(violation.name)},\n")
        builder.append("$fieldIndent\"line\": ${violation.line},\n")
        builder.append("$fieldIndent\"visibility\": ${jsonString(violation.visibility)}\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for KDoc [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendKDocViolationsJson(
    builder: StringBuilder,
    violations: List<KDocViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        val missingJson = violation.missing.joinToString(", ", transform = ::jsonString)
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"name\": ${jsonString(violation.name)},\n")
        builder.append("$fieldIndent\"line\": ${violation.line},\n")
        builder.append("$fieldIndent\"missing\": [$missingJson]\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for constant-order [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendConstantOrderViolationsJson(
    builder: StringBuilder,
    violations: List<ConstantOrderViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"container\": ${jsonString(violation.containerName)},\n")
        builder.append("$fieldIndent\"member\": ${jsonString(violation.memberName)},\n")
        builder.append("$fieldIndent\"line\": ${violation.line}\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for nested-class-order [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendNestedClassOrderViolationsJson(
    builder: StringBuilder,
    violations: List<NestedClassOrderViolation>,
    indent: String
) {
    if (violations.isEmpty())
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    violations.forEachIndexed { index, violation ->
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(violation.path)},\n")
        builder.append("$fieldIndent\"container\": ${jsonString(violation.containerName)},\n")
        builder.append("$fieldIndent\"nestedClass\": ${jsonString(violation.nestedClassName)},\n")
        builder.append("$fieldIndent\"line\": ${violation.line}\n")
        builder.append("$itemIndent}")
        if (index < violations.lastIndex)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends JSON elements for style [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendStyleViolationsJson(
    builder: StringBuilder,
    violations: List<StyleViolation>,
    indent: String
) {
    appendRuleMessageViolationsJson(
        builder = builder,
        size = violations.size,
        indent = indent,
        pathAt = { violations[it].path },
        ruleAt = { violations[it].rule },
        lineAt = { violations[it].line },
        messageAt = { violations[it].message }
    )
}

/**
 * Appends JSON elements for convention [violations] inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param violations Violations to serialize.
 * @param indent Base indentation prefix.
 */
internal fun LintReportFormatter.appendConventionViolationsJson(
    builder: StringBuilder,
    violations: List<ConventionViolation>,
    indent: String
) {
    appendRuleMessageViolationsJson(
        builder = builder,
        size = violations.size,
        indent = indent,
        pathAt = { violations[it].path },
        ruleAt = { violations[it].rule },
        lineAt = { violations[it].line },
        messageAt = { violations[it].message }
    )
}

/**
 * Appends generic `(path, rule, line, message)` JSON objects inside an array literal.
 *
 * @param builder Output JSON buffer.
 * @param size Number of violations to serialize.
 * @param indent Base indentation prefix.
 * @param pathAt Accessor returning the file path at an index.
 * @param ruleAt Accessor returning the rule identifier at an index.
 * @param lineAt Accessor returning the line number at an index.
 * @param messageAt Accessor returning the violation message at an index.
 */
internal fun LintReportFormatter.appendRuleMessageViolationsJson(
    builder: StringBuilder,
    size: Int,
    indent: String,
    pathAt: (Int) -> String,
    ruleAt: (Int) -> String,
    lineAt: (Int) -> Int,
    messageAt: (Int) -> String
) {
    if (size == 0)
        return

    val itemIndent = "$indent  "
    val fieldIndent = "$indent    "
    builder.append('\n')
    for (index in 0 until size) {
        builder.append("$itemIndent{\n")
        builder.append("$fieldIndent\"path\": ${jsonString(pathAt(index))},\n")
        builder.append("$fieldIndent\"rule\": ${jsonString(ruleAt(index))},\n")
        builder.append("$fieldIndent\"line\": ${lineAt(index)},\n")
        builder.append("$fieldIndent\"message\": ${jsonString(messageAt(index))}\n")
        builder.append("$itemIndent}")
        if (index < size - 1)
            builder.append(',')
        builder.append('\n')
    }
    builder.append(indent)
}

/**
 * Appends per-file line-length violation counts sorted by descending count.
 *
 * @param builder Output buffer receiving count rows.
 * @param violations All detected line-length violations.
 */
internal fun LintReportFormatter.appendLineLengthCounts(
    builder: StringBuilder,
    violations: List<LineLengthViolation>
) {
    val counts = LinkedHashMap<String, Int>()
    for (violation in violations)
        counts[violation.path] = (counts[violation.path] ?: 0) + 1

    val sorted = counts.entries.sortedWith(
        compareByDescending(Map.Entry<String, Int>::value)
            .thenBy(Map.Entry<String, Int>::key)
    )
    for ((path, count) in sorted)
        builder.append("%4d  %s\n".format(count, path))
}

/**
 * Appends one JSON-escaped representation of [character] to [builder].
 *
 * @param builder Output JSON buffer.
 * @param character Source character to escape.
 */
internal fun LintReportFormatter.appendEscapedJsonChar(builder: StringBuilder, character: Char) {
    when (character) {
        '"' -> builder.append("\\\"")
        '\\' -> builder.append("\\\\")
        '\b' -> builder.append("\\b")
        '\u000C' -> builder.append("\\f")
        '\n' -> builder.append("\\n")
        '\r' -> builder.append("\\r")
        '\t' -> builder.append("\\t")
        else -> appendControlOrLiteral(builder, character)
    }
}

/**
 * Formats control characters below ASCII space as `\uXXXX` and writes others verbatim.
 *
 * @param builder Output JSON buffer.
 * @param character Source character to append.
 */
internal fun LintReportFormatter.appendControlOrLiteral(builder: StringBuilder, character: Char) {
    if (character < ' ')
        builder.append("\\u%04x".format(character.code))
    else
        builder.append(character)
}
