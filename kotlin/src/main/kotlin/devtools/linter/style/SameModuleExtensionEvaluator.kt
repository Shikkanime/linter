package devtools.linter.style

import devtools.linter.StyleViolation
import devtools.linter.complexity.DeclaredType
import devtools.linter.complexity.ExtensionDeclaration

internal data class FileExtensionIndex(
    val declaredTypes: List<DeclaredType>,
    val extensionDeclarations: List<ExtensionDeclaration>,
    val explicitImportPackages: Map<String, String>
)

internal object SameModuleExtensionEvaluator {
    /**
     * Evaluates extension declarations across analyzed files and appends violations for
     * extensions targeting types declared in the same module/source-set.
     *
     * @param files Per-file declared types, extensions, and explicit import packages.
     * @param target Output list receiving `same-module-extension` [StyleViolation]s.
     */
    fun evaluate(files: List<FileExtensionIndex>, target: MutableList<StyleViolation>) {
        val typesByModule = indexTypesByModule(files)
        if (typesByModule.isEmpty())
            return

        for (file in files)
            evaluateFile(file, typesByModule, target)
    }

    /**
     * Groups declared types by module root for fast lookup during extension resolution.
     *
     * @param files Per-file extension indices.
     * @return Map from module root to declared types in that module.
     */
    private fun indexTypesByModule(
        files: List<FileExtensionIndex>
    ): HashMap<String, ArrayList<DeclaredType>> {
        val index = HashMap<String, ArrayList<DeclaredType>>()
        for (file in files) {
            for (declared in file.declaredTypes) {
                index.getOrPut(declared.moduleRoot) { ArrayList() }
                    .add(declared)
            }
        }
        return index
    }

    /**
     * Resolves all extension declarations inside [file] against [typesByModule].
     *
     * @param file Extension metadata collected from a single source file.
     * @param typesByModule Declared types indexed by module root.
     * @param target Output list receiving violations for [file].
     */
    private fun evaluateFile(
        file: FileExtensionIndex,
        typesByModule: Map<String, List<DeclaredType>>,
        target: MutableList<StyleViolation>
    ) {
        for (ext in file.extensionDeclarations) {
            val moduleTypes = typesByModule[ext.moduleRoot] ?: continue
            val matched = resolveTarget(ext, file.explicitImportPackages, moduleTypes) ?: continue
            if (matched.isFunInterface)
                continue
            target.add(
                StyleViolation(
                    path = ext.path,
                    rule = "same-module-extension",
                    line = ext.line,
                    message = "Extension '${ext.receiverQualifiedName}.${ext.memberName}' targets " +
                        "'${matched.qualifiedName}' declared in the same module; move it into " +
                        "'${matched.qualifiedName}' or a collaborating class."
                )
            )
        }
    }

    /**
     * Finds a matching same-module [DeclaredType] for [ext], respecting explicit imports.
     *
     * @param ext Extension declaration to resolve.
     * @param explicitImports Map from imported simple name (or alias) to full import path.
     * @param moduleTypes All types declared in the same module root as [ext].
     * @return Matched [DeclaredType], or null when targeting an external or disambiguated type.
     */
    private fun resolveTarget(
        ext: ExtensionDeclaration,
        explicitImports: Map<String, String>,
        moduleTypes: List<DeclaredType>
    ): DeclaredType? {
        val rootSegment = ext.receiverQualifiedName.substringBefore('.')
        val importedPath = explicitImports[rootSegment]
        if (importedPath != null)
            return matchByImport(ext, importedPath, rootSegment, moduleTypes)
        return matchSamePackage(ext, moduleTypes)
    }

    /**
     * Matches [ext] against same-module types matching [importedPath], returning null if external.
     *
     * @param ext Extension declaration being resolved.
     * @param importedPath Full qualified import path (without alias) for [rootSegment].
     * @param rootSegment Leading identifier segment of the extension receiver.
     * @param moduleTypes Types declared in the same module root.
     * @return Matching [DeclaredType], or null when the import points to an external type.
     */
    private fun matchByImport(
        ext: ExtensionDeclaration,
        importedPath: String,
        rootSegment: String,
        moduleTypes: List<DeclaredType>
    ): DeclaredType? {
        val rest = if (ext.receiverQualifiedName.length > rootSegment.length)
            ext.receiverQualifiedName.substring(rootSegment.length)
        else
            ""
        val resolvedFull = importedPath + rest
        for (candidate in moduleTypes) {
            val candidateFull = if (candidate.packageName.isEmpty())
                candidate.qualifiedName
            else
                "${candidate.packageName}.${candidate.qualifiedName}"
            if (candidateFull == resolvedFull)
                return candidate
        }
        return null
    }

    /**
     * Matches [ext] in the same package and module when no explicit import applies.
     *
     * @param ext Extension declaration being resolved.
     * @param moduleTypes Types declared in the same module root.
     * @return Matching [DeclaredType] in the same package, or null if absent.
     */
    private fun matchSamePackage(
        ext: ExtensionDeclaration,
        moduleTypes: List<DeclaredType>
    ): DeclaredType? {
        for (candidate in moduleTypes) {
            if (candidate.packageName != ext.packageName)
                continue
            if (candidate.qualifiedName == ext.receiverQualifiedName)
                return candidate
        }
        return null
    }
}
