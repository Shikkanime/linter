package devtools.linter

import devtools.linter.conventions.ConventionOptions

internal object LintPathSupport {
    /**
     * Checks whether [path] starts with any prefix in [excludedPrefixes].
     *
     * @param path Relative file display path.
     * @param excludedPrefixes Excluded path prefixes.
     * @return True when [path] is excluded.
     */
    fun isExcludedPath(path: String, excludedPrefixes: Set<String>): Boolean {
        for (prefix in excludedPrefixes) {
            if (path.startsWith(prefix))
                return true
        }
        return false
    }

    /**
     * Resolves file-specific convention options (DTO, internal visibility, test checks) for [displayPath].
     *
     * @param displayPath Relative display path.
     * @param request Active lint configuration.
     * @return File-scoped [ConventionOptions].
     */
    fun buildConventionOptions(displayPath: String, request: LintRequest): ConventionOptions {
        val isDto = !isTestPath(displayPath) && matchesAnyMarker(displayPath, request.conventionsDtoPathMarkers)
        val internalLabel = firstMatchingPrefix(displayPath, request.conventionsInternalPaths)
        return ConventionOptions(
            enabled = true,
            requirePackageDeclaration = request.conventionsRequirePackage,
            isDtoFile = isDto,
            forbidDtoNullableDefaults = request.conventionsForbidDtoNullableDefaults,
            oneDtoClassPerFile = request.conventionsOneDtoClassPerFile,
            requireInternalTopLevel = internalLabel != null,
            internalPathLabel = internalLabel ?: "",
            isTestFile = isTestExecutionPath(displayPath),
            isMockKBuilderFile = displayPath.endsWith("Builder.kt"),
            requireBacktickTestNames = request.conventionsRequireBacktickTestNames,
            requireDisplayName = request.conventionsRequireDisplayName,
            requireMockKExtension = request.conventionsRequireMockKExtension,
            forbidDirectMockK = request.conventionsForbidDirectMockK,
            forbidTestReturnType = request.conventionsForbidTestReturnType
        )
    }

    /**
     * Reports any forbidden directory segment present inside [displayPath].
     *
     * @param displayPath Relative display path.
     * @param segments Configured forbidden path segments.
     * @return List of `forbidden-path-prefix` violations for [displayPath].
     */
    fun checkForbiddenPathSegments(
        displayPath: String,
        segments: Set<String>
    ): List<ConventionViolation> {
        if (segments.isEmpty())
            return emptyList()
        var violations: ArrayList<ConventionViolation>? = null
        for (segment in segments) {
            if (displayPath.contains(segment)) {
                val target = violations
                    ?: ArrayList<ConventionViolation>(1)
                        .also { violations = it }
                target.add(
                    ConventionViolation(
                        path = displayPath,
                        rule = "forbidden-path-prefix",
                        line = 1,
                        message = "Source path contains forbidden segment '$segment'; " +
                            "omit the package prefix directory."
                    )
                )
            }
        }
        return violations ?: emptyList()
    }

    /**
     * Combines path-based convention violations with parser-collected convention violations.
     *
     * @param pathViolations Violations raised from the file path itself.
     * @param parsedViolations Violations raised during token parsing.
     * @return Combined violation list without copying when either input is empty.
     */
    fun mergePathViolations(
        pathViolations: List<ConventionViolation>,
        parsedViolations: List<ConventionViolation>
    ): List<ConventionViolation> {
        if (pathViolations.isEmpty())
            return parsedViolations
        if (parsedViolations.isEmpty())
            return pathViolations
        val combined = ArrayList<ConventionViolation>(pathViolations.size + parsedViolations.size)
        combined.addAll(pathViolations)
        combined.addAll(parsedViolations)
        return combined
    }

    /**
     * Checks whether [path] contains any marker substring from [markers].
     *
     * @param path Relative display path.
     * @param markers Substring markers to search for.
     * @return True when any marker occurs in [path].
     */
    fun matchesAnyMarker(path: String, markers: Set<String>): Boolean {
        for (marker in markers) {
            if (path.contains(marker))
                return true
        }
        return false
    }

    /**
     * Returns the first prefix in [prefixes] that [path] starts with, or null if none match.
     *
     * @param path Relative display path.
     * @param prefixes Candidate path prefixes.
     * @return First matching prefix, or null.
     */
    fun firstMatchingPrefix(path: String, prefixes: Set<String>): String? {
        for (prefix in prefixes) {
            if (path.startsWith(prefix))
                return prefix
        }
        return null
    }

    /**
     * Determines whether file-length checks should run on [displayPath] under [request].
     *
     * @param displayPath Relative display path.
     * @param request Active lint configuration.
     * @return True when file-length checks apply to [displayPath].
     */
    fun shouldRunFileLength(displayPath: String, request: LintRequest): Boolean =
        request.maxFileLines > 0 &&
            shouldRunRule(request.fileLengthEnabled, displayPath, request.fileLengthSuffixes) &&
            !(request.fileLengthExcludeTestFiles && isTestPath(displayPath)) &&
            !isExcludedPath(displayPath, request.fileLengthExcludedPaths)

    /**
     * Determines whether KDoc checks should run on [displayPath] under [request].
     *
     * @param displayPath Relative display path.
     * @param request Active lint configuration.
     * @return True when KDoc rules apply to [displayPath].
     */
    fun shouldRunKDoc(displayPath: String, request: LintRequest): Boolean =
        shouldRunRule(request.kdocEnabled, displayPath, request.kdocSuffixes) &&
            !(request.kdocExcludeTestFiles && isTestPath(displayPath))

    /**
     * Returns whether [displayPath] belongs to any test or test-fixture source set.
     *
     * @param displayPath Relative display path.
     * @return True for `test`, `integrationTest`, `perfTest`, or `testFixtures` paths.
     */
    fun isTestPath(displayPath: String): Boolean =
        isTestExecutionPath(displayPath) || isTestFixturesPath(displayPath)

    /**
     * Returns whether [displayPath] belongs to an executable test source set (`test`,
     * `integrationTest`, or `perfTest`).
     *
     * @param displayPath Relative display path.
     * @return True when [displayPath] holds test cases rather than test fixtures.
     */
    fun isTestExecutionPath(displayPath: String): Boolean =
        matchesSourceSet(displayPath, "test") ||
            matchesSourceSet(displayPath, "integrationTest") ||
            matchesSourceSet(displayPath, "perfTest")

    /**
     * Returns whether [displayPath] belongs to a `testFixtures` source set.
     *
     * @param displayPath Relative display path.
     * @return True when [displayPath] is inside `testFixtures`.
     */
    fun isTestFixturesPath(displayPath: String): Boolean =
        matchesSourceSet(displayPath, "testFixtures")

    /**
     * Checks whether [displayPath] sits inside the named Gradle [sourceSet] directory.
     *
     * @param displayPath Relative display path.
     * @param sourceSet Gradle source set directory name.
     * @return True when [displayPath] matches [sourceSet].
     */
    fun matchesSourceSet(displayPath: String, sourceSet: String): Boolean {
        if (displayPath.contains("/$sourceSet/"))
            return true
        return displayPath.startsWith("src/$sourceSet/") || displayPath.startsWith("$sourceSet/")
    }

    /**
     * Checks whether an individual rule is enabled and matches [displayPath] by filename suffix.
     *
     * @param enabled Rule activation flag.
     * @param displayPath Relative display path.
     * @param suffixes Allowed filename suffixes for the rule.
     * @return True when the rule should execute on [displayPath].
     */
    fun shouldRunRule(enabled: Boolean, displayPath: String, suffixes: Set<String>): Boolean =
        enabled && matchesAnySuffix(displayPath, suffixes)

    /**
     * Checks whether [path] ends with any suffix in [suffixes].
     *
     * @param path Relative display path.
     * @param suffixes Allowed filename suffixes.
     * @return True when at least one suffix matches.
     */
    fun matchesAnySuffix(path: String, suffixes: Set<String>): Boolean =
        suffixes.any { suffix -> path.endsWith(suffix) }

    /**
     * Extracts the Gradle module and source-set root prefix for [displayPath].
     *
     * For example, `admin/src/main/kotlin/Foo.kt` yields `admin/src/main`,
     * `src/test/kotlin/FooTest.kt` yields `src/test`, and flat paths yield `""`.
     *
     * @param displayPath Normalized relative display path using forward slashes.
     * @return Module/source-set root key used to group same-module declarations.
     */
    fun moduleRoot(displayPath: String): String {
        val normalized = displayPath.replace('\\', '/')
        val markerIndex = normalized.indexOf("/src/")
        if (markerIndex >= 0) {
            val sourceSetStart = markerIndex + "/src/".length
            val nextSlash = normalized.indexOf('/', sourceSetStart)
            return if (nextSlash >= 0)
                normalized.substring(0, nextSlash)
            else
                normalized
        }
        if (normalized.startsWith("src/")) {
            val nextSlash = normalized.indexOf('/', "src/".length)
            return if (nextSlash >= 0)
                normalized.substring(0, nextSlash)
            else
                normalized
        }
        return ""
    }

    /**
     * Collects the union of filename suffixes across all rules enabled in [request].
     *
     * @param request Active lint configuration.
     * @return Combined set of file suffixes to discover.
     */
    fun collectActiveSuffixes(request: LintRequest): Set<String> {
        val result = LinkedHashSet<String>()
        if (request.complexityEnabled)
            result.addAll(request.complexitySuffixes)
        if (request.lineLengthEnabled)
            result.addAll(request.lineLengthSuffixes)
        if (request.fileLengthEnabled)
            result.addAll(request.fileLengthSuffixes)
        if (request.unusedImportsEnabled)
            result.addAll(request.unusedImportsSuffixes)
        if (request.unusedFunctionsEnabled)
            result.addAll(request.unusedFunctionsSuffixes)
        if (request.kdocEnabled)
            result.addAll(request.kdocSuffixes)
        if (request.constantOrderEnabled)
            result.addAll(request.constantOrderSuffixes)
        if (request.nestedClassOrderEnabled)
            result.addAll(request.nestedClassOrderSuffixes)
        if (request.styleEnabled)
            result.addAll(request.styleSuffixes)
        if (request.conventionsEnabled)
            result.addAll(request.conventionsSuffixes)
        return result
    }
}
