package devtools.linter

import devtools.linter.filelength.FileLengthStreamScanner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FileLengthRuleTest {
    @Test
    @DisplayName("counts only code lines by default including nested block comments and trailing comments")
    fun `counts only code lines by default`() {
        val source = """
            // single-line comment

            /** KDoc block comment */
            /* outer /* nested */ still outer */
            val a = 1 // trailing comment counts
            val url = "https://example.com"
            /* inline */ val b = 2
            val c = 3
        """.trimIndent() + "\n"

        val over = scanText(source, maxLines = 3)
        assertNotNull(over)
        assertEquals(4, over!!.lineCount)
        assertEquals(3, over.maxLines)
        assertTrue(over.codeLinesOnly)

        assertNull(scanText(source, maxLines = 4))
    }

    @Test
    @DisplayName("handles tiny chunk boundaries and CRLF line endings")
    fun `handles chunk boundaries and crlf`() {
        val source = "val a = 1 /* block\r\ncomment */ val b = 2\r\n// only comment\r\nval c = 3"
        val scanner = FileLengthStreamScanner("Demo.kt", maxLines = 2, ignoreComments = true)
        val chars = source.toCharArray()
        var offset = 0
        while (offset < chars.size) {
            val count = minOf(3, chars.size - offset)
            scanner.feed(chars, offset, count)
            offset += count
        }

        val violation = scanner.finish()
        assertNotNull(violation)
        assertEquals(3, violation!!.lineCount)
    }

    @Test
    @DisplayName("counts raw lines when ignoreComments and ignoreBlankLines are false")
    fun `counts raw lines when ignoring disabled`() {
        val source = "// comment\n\nval a = 1\n"
        val violation = scanText(
            source = source,
            maxLines = 2,
            ignoreComments = false,
            ignoreBlankLines = false
        )
        assertNotNull(violation)
        assertEquals(3, violation!!.lineCount)
        assertEquals(false, violation.codeLinesOnly)
    }

    @Test
    @DisplayName("excludes test files and excludedPaths in KotlinLinterEngine")
    fun `excludes test files and excluded paths`(@TempDir tempDir: Path) {
        val mainFile = tempDir.resolve("src/main/kotlin/Big.kt")
        val testFile = tempDir.resolve("src/test/kotlin/BigTest.kt")
        val excludedFile = tempDir.resolve("src/main/kotlin/generated/BigGen.kt")
        Files.createDirectories(mainFile.parent)
        Files.createDirectories(testFile.parent)
        Files.createDirectories(excludedFile.parent)

        val content = "val a = 1\nval b = 2\n"
        Files.writeString(mainFile, content)
        Files.writeString(testFile, content)
        Files.writeString(excludedFile, content)

        val summary = KotlinLinterEngine.lintPaths(
            roots = listOf(tempDir),
            baseDirectory = tempDir,
            request = LintRequest.none()
                .copy(
                    fileLengthEnabled = true,
                    maxFileLines = 1,
                    fileLengthExcludeTestFiles = true,
                    fileLengthExcludedPaths = setOf("src/main/kotlin/generated/")
                )
        )
        assertEquals(1, summary.fileLengthViolations.size)
        assertEquals("src/main/kotlin/Big.kt", summary.fileLengthViolations.single().path)
    }

    private fun scanText(
        source: String,
        maxLines: Int,
        ignoreComments: Boolean = true,
        ignoreBlankLines: Boolean = true
    ): FileLengthViolation? {
        val scanner = FileLengthStreamScanner(
            displayPath = "Sample.kt",
            maxLines = maxLines,
            ignoreComments = ignoreComments,
            ignoreBlankLines = ignoreBlankLines
        )
        val chars = source.toCharArray()
        scanner.feed(chars, 0, chars.size)
        return scanner.finish()
    }
}
