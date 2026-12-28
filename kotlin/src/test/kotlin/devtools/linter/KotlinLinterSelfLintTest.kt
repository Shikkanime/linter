package devtools.linter

import devtools.linter.formatting.CompactLintReportFormatter
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class KotlinLinterSelfLintTest {
    @Test
    @DisplayName("kotlin linter passes all of its own lint rules with zero violations")
    fun `kotlin linter passes all of its own lint rules with zero violations`() {
        val projectRoot = Path.of("")
            .toAbsolutePath()
            .normalize()
        assertTrue(
            Files.isRegularFile(projectRoot.resolve("build.gradle.kts")),
            "Expected Gradle project root at $projectRoot"
        )

        val request = LintRequest(
            excludedDirectories = LinterDefaults.EXCLUDED_DIRECTORIES - "linter"
        )
        val summary = KotlinLinterEngine.lintPaths(
            roots = listOf(projectRoot),
            baseDirectory = projectRoot,
            request = request
        )
        assertTrue(
            summary.analyzedFiles > 20,
            "Expected more than 20 analyzed files, got ${summary.analyzedFiles}"
        )

        val complexityOver = summary.complexityReports.count { it.complexity > LinterDefaults.MAX_COMPLEXITY }
        val totalViolations = complexityOver +
            summary.lineLengthViolations.size +
            summary.fileLengthViolations.size +
            summary.unusedImports.size +
            summary.unusedFunctions.size +
            summary.kdocViolations.size +
            summary.constantOrderViolations.size +
            summary.nestedClassOrderViolations.size +
            summary.styleViolations.size +
            summary.conventionViolations.size
        val report = if (totalViolations > 0)
            CompactLintReportFormatter.formatGroupedText(
                summary = summary,
                maxComplexity = LinterDefaults.MAX_COMPLEXITY,
                maxLength = LinterDefaults.MAX_LINE_LENGTH,
                showAll = false,
                explain = true
            )
        else
            ""

        assertEquals(0, totalViolations, "Self-lint failed:\n$report")
    }
}
