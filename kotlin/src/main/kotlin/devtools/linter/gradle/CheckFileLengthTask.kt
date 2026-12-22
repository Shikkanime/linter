package devtools.linter.gradle

import devtools.linter.KotlinLinterEngine
import devtools.linter.LintRequest
import devtools.linter.formatting.LintReportFormatter
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option

abstract class CheckFileLengthTask : DefaultTask() {
    @get:Internal
    abstract val baseDirectory: DirectoryProperty

    @get:Internal
    abstract val sourcePaths: ConfigurableFileCollection

    @get:Input
    abstract val maxLines: Property<Int>

    @get:Input
    abstract val ignoreComments: Property<Boolean>

    @get:Input
    abstract val ignoreBlankLines: Property<Boolean>

    @get:Input
    abstract val excludeTestFiles: Property<Boolean>

    @get:Input
    abstract val excludedPaths: SetProperty<String>

    @get:Input
    abstract val suffixes: SetProperty<String>

    @get:Input
    abstract val excludedDirectories: SetProperty<String>

    @get:Input
    abstract val failOnViolation: Property<Boolean>

    @get:Input
    @get:Optional
    @get:Option(
        option = "paths",
        description = "Files or directories to scan (comma-separated or repeated)."
    )
    abstract val targetPaths: ListProperty<String>

    @get:Input
    @get:Optional
    @get:Option(
        option = "max-lines",
        description = "Override the maximum effective lines per file."
    )
    abstract val maxLinesOption: Property<String>

    @get:Input
    @get:Option(
        option = "json",
        description = "Emit machine-readable JSON output."
    )
    abstract val jsonOutput: Property<Boolean>

    @get:Input
    @get:Option(
        option = "no-fail",
        description = "Always succeed even when file length violations are found."
    )
    abstract val noFail: Property<Boolean>

    /**
     * Checks all matching source files for files exceeding the configured line limit.
     */
    @TaskAction
    fun runCheck() {
        val threshold = TaskOptionSupport.resolveNonNegativeInt(
            rawOverride = maxLinesOption.orNull,
            optionName = "--max-lines",
            defaultValue = maxLines.get()
        )
        val baseDir = baseDirectory.get()
            .asFile
            .toPath()
        val roots = TaskOptionSupport.resolveScanRoots(
            baseDir = baseDir,
            cliPaths = targetPaths.orElse(emptyList())
                .get(),
            configuredRoots = sourcePaths.files
        )

        val request = LintRequest.none(excludedDirectories.get())
            .copy(
                fileLengthEnabled = true,
                maxFileLines = threshold,
                fileLengthIgnoreComments = ignoreComments.get(),
                fileLengthIgnoreBlankLines = ignoreBlankLines.get(),
                fileLengthExcludeTestFiles = excludeTestFiles.get(),
                fileLengthExcludedPaths = excludedPaths.get(),
                fileLengthSuffixes = suffixes.get()
            )
        val violations = KotlinLinterEngine.lintPaths(roots, baseDir, request).fileLengthViolations

        val rendered = if (jsonOutput.get())
            LintReportFormatter.formatFileLengthJson(violations, threshold)
        else
            LintReportFormatter.formatFileLengthText(violations, threshold)

        println(rendered)

        val shouldFail = failOnViolation.get() && !noFail.get()
        if (violations.isNotEmpty() && shouldFail) {
            throw GradleException(
                "${violations.size} file(s) exceeded $threshold lines."
            )
        }
    }
}
