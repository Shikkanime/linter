package devtools.linter.complexity

import devtools.linter.ConstantOrderViolation
import devtools.linter.ConventionViolation
import devtools.linter.FunctionReport
import devtools.linter.KDocViolation
import devtools.linter.NestedClassOrderViolation
import devtools.linter.StyleViolation
import devtools.linter.UnusedFunctionViolation
import devtools.linter.UnusedImportViolation
import devtools.linter.unused.DeclaredFunction

internal data class DeclaredType(
    val simpleName: String,
    val qualifiedName: String,
    val packageName: String,
    val moduleRoot: String,
    val isFunInterface: Boolean
)

internal data class ExtensionDeclaration(
    val path: String,
    val packageName: String,
    val moduleRoot: String,
    val receiverSimpleName: String,
    val receiverQualifiedName: String,
    val memberName: String,
    val line: Int
)

internal data class ParsedFileResult(
    val complexityReports: List<FunctionReport>,
    val unusedImports: List<UnusedImportViolation>,
    val unusedPrivateFunctions: List<UnusedFunctionViolation>,
    val nonPrivateDeclarations: List<DeclaredFunction>,
    val calledNames: Set<String>,
    val kdocViolations: List<KDocViolation> = emptyList(),
    val constantOrderViolations: List<ConstantOrderViolation> = emptyList(),
    val nestedClassOrderViolations: List<NestedClassOrderViolation> = emptyList(),
    val styleViolations: List<StyleViolation> = emptyList(),
    val conventionViolations: List<ConventionViolation> = emptyList(),
    val declaredTypes: List<DeclaredType> = emptyList(),
    val extensionDeclarations: List<ExtensionDeclaration> = emptyList(),
    val explicitImportPackages: Map<String, String> = emptyMap()
)

internal data class DeclarationState(
    var startTokenIndex: Int = -1,
    var startLine: Int = -1,
    var startIndent: Int = -1,
    var pendingCompanion: Boolean = false,
    var pendingEnum: Boolean = false,
    var lastPropertyName: String? = null,
    var lastPropertyEndLine: Int = -1,
    var lastPropertyIsImmutableEligible: Boolean = false,
    var lastPropertySuppressed: Boolean = false,
    var visibility: String = "public",
    var isOverride: Boolean = false,
    var isOpenOrAbstract: Boolean = false,
    var isSealedOrExternal: Boolean = false,
    var isConst: Boolean = false,
    var isTestAnnotated: Boolean = false,
    var isTestMethodAnnotated: Boolean = false,
    var hasAtTestAnnotation: Boolean = false,
    var isNestedTestAnnotated: Boolean = false,
    var hasDisplayName: Boolean = false,
    var hasSerializableAnnotation: Boolean = false,
    var hasMockKExtension: Boolean = false,
    var hasMockKPropertyAnnotation: Boolean = false,
    var suppressed: Boolean = false,
    var excludedFromUnused: Boolean = false
)

internal class ContainerValState(
    val isInterface: Boolean,
    val isSerializable: Boolean,
    val isFunInterface: Boolean = false
) {
    val immutableValNames: ArrayList<String> = ArrayList(8)
    var totalFunctionCount: Int = 0
    var abstractFunctionCount: Int = 0
    var hasGenericAbstractFunction: Boolean = false
    var hasDefaultParamAbstractFunction: Boolean = false
    var abstractPropertyCount: Int = 0
    var pendingPropNeedsGet: Boolean = false
    var pendingPropNeedsSet: Boolean = false
}

internal data class BlockOrderState(
    var seenNonConstantMember: Boolean = false,
    var seenNonNestedMember: Boolean = false,
    var foundConstant: Boolean = false,
    var sawMockKProperty: Boolean = false,
    val hasMockKExtension: Boolean = false
)

internal data class ParamReadState(
    var parenDepth: Int = 1,
    var angleDepth: Int = 0,
    var bracketDepth: Int = 0,
    var inDefault: Boolean = false,
    var expectingName: Boolean = true,
    var prevKind: TokenKind? = null
)

internal data class SignatureInfo(
    var bodyStart: TokenKind = TokenKind.EOF,
    var hasExplicitReturnType: Boolean = false,
    var isExplicitUnitReturn: Boolean = false,
    var isUnitReturn: Boolean = false
)
