import 'dart:io';

import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:analyzer/source/line_info.dart';
import 'package:path/path.dart' as p;

import '../config.dart';
import '../models.dart';

/// Metadata for a single `extension` targeting a non-exempt named type.
class ExtensionDeclarationInfo {
  /// Optional name declared on the extension, or `'<unnamed>'`.
  final String extensionName;

  /// Import prefix used on the extended type, or `null` when unprefixed.
  final String? importPrefix;

  /// Simple name of the extended type.
  final String targetTypeName;

  /// Relative POSIX path of the file containing the extension.
  final String filePath;

  /// Normalized module root key returned by [dartModuleRoot].
  final String moduleRoot;

  /// One-based line number of the `extension` declaration.
  final int line;

  /// One-based column number of the `extension` declaration.
  final int column;

  /// Character offset of the `extension` keyword or name token.
  final int offset;

  /// Character length of the highlighted span.
  final int length;

  /// Creates an [ExtensionDeclarationInfo] for [extensionName] targeting
  /// [targetTypeName] (with optional [importPrefix]) in [filePath] and
  /// [moduleRoot] at [line], [column], [offset], and [length].
  const ExtensionDeclarationInfo({
    required this.extensionName,
    required this.importPrefix,
    required this.targetTypeName,
    required this.filePath,
    required this.moduleRoot,
    required this.line,
    required this.column,
    required this.offset,
    required this.length,
  });
}

/// Extension metadata and declared types extracted from a single Dart file.
class FileExtensionData {
  /// Relative POSIX path of the scanned file.
  final String filePath;

  /// Normalized module root key returned by [dartModuleRoot].
  final String moduleRoot;

  /// Names of `class`, `mixin`, `enum`, and `extension type` declarations.
  final Set<String> declaredTypes;

  /// Eligible `extension ... on ...` declarations in this file.
  final List<ExtensionDeclarationInfo> extensions;

  /// Map from import alias (`as prefix`) to imported URI string.
  final Map<String, String> prefixUris;

  /// Relative import URIs declared in this file.
  final List<String> relativeImports;

  /// Creates a [FileExtensionData] for [filePath] under [moduleRoot] with
  /// [declaredTypes], [extensions], [prefixUris], and [relativeImports].
  const FileExtensionData({
    required this.filePath,
    required this.moduleRoot,
    required this.declaredTypes,
    required this.extensions,
    required this.prefixUris,
    required this.relativeImports,
  });
}

/// Extracts the module/source-set root prefix for a normalized [relativePath].
///
/// Maps `packages/models/lib/user.dart` to `'packages/models/lib'`,
/// `lib/a.dart` to `'lib'`, `test/a_test.dart` to `'test'`, and flat paths
/// to `''`.
String dartModuleRoot(String relativePath) {
  final norm = normalizeRelativePath(relativePath);
  for (final root in const ['lib', 'test', 'integration_test', 'benchmark']) {
    final nested = '/$root/';
    final idx = norm.indexOf(nested);
    if (idx >= 0) return norm.substring(0, idx + nested.length - 1);
    if (norm.startsWith('$root/')) return root;
  }
  return '';
}

/// Collects declared types, eligible extensions, and import info from [unit]
/// at [filePath] using [lineInfo].
FileExtensionData collectExtensionData({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
}) {
  final moduleRoot = dartModuleRoot(filePath);
  final collector = _ExtensionCollector(lineInfo, filePath, moduleRoot);
  unit.accept(collector);
  return FileExtensionData(
    filePath: filePath,
    moduleRoot: moduleRoot,
    declaredTypes: collector.declaredTypes,
    extensions: collector.extensions,
    prefixUris: collector.prefixUris,
    relativeImports: collector.relativeImports,
  );
}

/// Evaluates cross-file same-module extension violations across [files]
/// according to [config].
List<LintViolation> evaluateSameModuleExtensions({
  required List<FileExtensionData> files,
  required SimpleRuleConfig config,
}) {
  if (!config.enabled) return const [];
  final typesByModule = <String, Set<String>>{};
  for (final file in files) {
    typesByModule
        .putIfAbsent(file.moduleRoot, () => <String>{})
        .addAll(file.declaredTypes);
  }

  final violations = <LintViolation>[];
  for (final file in files) {
    final moduleTypes = typesByModule[file.moduleRoot];
    if (moduleTypes == null || moduleTypes.isEmpty) continue;
    _checkFileExtensions(file, moduleTypes, violations);
  }
  return violations;
}

/// Checks same-module extensions for a single [unit] at [filePath] (backed by
/// [absoluteFilePath]) using [lineInfo] and [config], resolving same-module
/// relative imports for the native analyzer plugin.
List<LintViolation> checkSameModuleExtensionsInUnit({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required String absoluteFilePath,
  required SimpleRuleConfig config,
}) {
  if (!config.enabled) return const [];
  final data = collectExtensionData(
    unit: unit,
    lineInfo: lineInfo,
    filePath: filePath,
  );
  if (data.extensions.isEmpty) return const [];

  final moduleTypes = <String>{...data.declaredTypes};
  final dir = File(absoluteFilePath).parent.path;
  for (final uri in data.relativeImports) {
    final targetPath = p.normalize(p.join(dir, uri));
    final targetFile = File(targetPath);
    if (!targetFile.existsSync()) continue;
    final relTarget = _relativeTargetPath(
      absoluteFilePath: absoluteFilePath,
      filePath: filePath,
      targetPath: targetPath,
    );
    if (dartModuleRoot(relTarget) != data.moduleRoot) continue;
    moduleTypes.addAll(_readDeclaredTypes(targetFile));
  }

  final violations = <LintViolation>[];
  _checkFileExtensions(data, moduleTypes, violations);
  return violations;
}

/// Appends violations to [violations] for each extension in [file] whose target
/// appears in [moduleTypes] without pointing to an external import prefix.
void _checkFileExtensions(
  FileExtensionData file,
  Set<String> moduleTypes,
  List<LintViolation> violations,
) {
  for (final ext in file.extensions) {
    if (!moduleTypes.contains(ext.targetTypeName)) continue;
    if (_isExternalPrefix(ext.importPrefix, file.prefixUris)) continue;
    violations.add(
      LintViolation(
        rule: RuleIds.sameModuleExtension,
        filePath: ext.filePath,
        line: ext.line,
        column: ext.column,
        offset: ext.offset,
        length: ext.length,
        message:
            'Extension "${ext.extensionName}" targets "${ext.targetTypeName}" '
            'declared in the same module; move its members into '
            '"${ext.targetTypeName}" or a collaborating class.',
        correction:
            'Move these members into "${ext.targetTypeName}" or a '
            'collaborating class.',
      ),
    );
  }
}

/// Returns whether [prefix] refers exclusively to a `dart:` or `package:` URI
/// in [prefixUris].
bool _isExternalPrefix(String? prefix, Map<String, String> prefixUris) {
  if (prefix == null) return false;
  final uri = prefixUris[prefix];
  if (uri == null) return false;
  return uri.startsWith('dart:') || uri.startsWith('package:');
}

/// Computes the relative path for [targetPath] using [absoluteFilePath] and
/// [filePath] as the anchor.
String _relativeTargetPath({
  required String absoluteFilePath,
  required String filePath,
  required String targetPath,
}) {
  final root = p.normalize(absoluteFilePath.replaceAll('\\', '/'));
  final rel = normalizeRelativePath(filePath);
  if (root.endsWith(rel)) {
    final baseDir = root.substring(0, root.length - rel.length);
    return normalizeRelativePath(p.relative(targetPath, from: baseDir));
  }
  return normalizeRelativePath(targetPath);
}

/// Parses [file] and returns its top-level declared type names.
Set<String> _readDeclaredTypes(File file) {
  try {
    final parsed = parseString(
      content: file.readAsStringSync(),
      path: file.path,
      throwIfDiagnostics: false,
    );
    final collector = _TypeOnlyCollector();
    parsed.unit.accept(collector);
    return collector.types;
  } on FileSystemException {
    return const {};
  }
}

class _TypeOnlyCollector extends SimpleAstVisitor<void> {
  final Set<String> types = {};

  @override
  void visitCompilationUnit(CompilationUnit node) {
    for (final declaration in node.declarations) {
      if (declaration is ClassDeclaration) {
        types.add(declaration.namePart.typeName.lexeme);
      } else if (declaration is MixinDeclaration) {
        types.add(declaration.name.lexeme);
      } else if (declaration is EnumDeclaration) {
        types.add(declaration.namePart.typeName.lexeme);
      } else if (declaration is ExtensionTypeDeclaration) {
        types.add(declaration.namePart.typeName.lexeme);
      }
    }
  }
}

class _ExtensionCollector extends SimpleAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final String moduleRoot;
  final Set<String> declaredTypes = {};
  final List<ExtensionDeclarationInfo> extensions = [];
  final Map<String, String> prefixUris = {};
  final List<String> relativeImports = [];

  _ExtensionCollector(this.lineInfo, this.filePath, this.moduleRoot);

  @override
  void visitCompilationUnit(CompilationUnit node) {
    for (final directive in node.directives) {
      if (directive is ImportDirective) _recordImport(directive);
    }
    for (final declaration in node.declarations) {
      _recordDeclaration(declaration);
    }
  }

  /// Records alias and relative-URI metadata from [directive].
  void _recordImport(ImportDirective directive) {
    final uri = directive.uri.stringValue;
    if (uri == null) return;
    final prefix = directive.prefix?.name;
    if (prefix != null) prefixUris[prefix] = uri;
    if (!uri.startsWith('dart:') && !uri.startsWith('package:')) {
      relativeImports.add(uri);
    }
  }

  /// Records a declared type or eligible extension from [declaration].
  void _recordDeclaration(CompilationUnitMember declaration) {
    if (declaration is ClassDeclaration) {
      declaredTypes.add(declaration.namePart.typeName.lexeme);
    } else if (declaration is MixinDeclaration) {
      declaredTypes.add(declaration.name.lexeme);
    } else if (declaration is EnumDeclaration) {
      declaredTypes.add(declaration.namePart.typeName.lexeme);
    } else if (declaration is ExtensionTypeDeclaration) {
      declaredTypes.add(declaration.namePart.typeName.lexeme);
    } else if (declaration is ExtensionDeclaration) {
      _recordExtension(declaration);
    }
  }

  /// Records [node] when its target is non-nullable and unspecialized.
  void _recordExtension(ExtensionDeclaration node) {
    final extendedType = node.onClause?.extendedType;
    if (extendedType is! NamedType ||
        extendedType.question != null ||
        _isSpecializedOrBounded(node.typeParameters, extendedType)) {
      return;
    }

    final token = node.name ?? node.extensionKeyword;
    final loc = lineInfo.getLocation(token.offset);
    extensions.add(
      ExtensionDeclarationInfo(
        extensionName: node.name?.lexeme ?? '<unnamed>',
        importPrefix: extendedType.importPrefix?.name.lexeme,
        targetTypeName: extendedType.name.lexeme,
        filePath: filePath,
        moduleRoot: moduleRoot,
        line: loc.lineNumber,
        column: loc.columnNumber,
        offset: token.offset,
        length: token.length,
      ),
    );
  }

  /// Returns whether [typeParams] or [extendedType] specialize the receiver.
  bool _isSpecializedOrBounded(
    TypeParameterList? typeParams,
    NamedType extendedType,
  ) {
    final unconstrained = <String>{};
    if (typeParams != null) {
      for (final param in typeParams.typeParameters) {
        if (param.bound != null) return true;
        unconstrained.add(param.name.lexeme);
      }
    }
    final args = extendedType.typeArguments?.arguments;
    if (args == null) return false;
    for (final arg in args) {
      if (arg is! NamedType ||
          arg.question != null ||
          arg.typeArguments != null) {
        return true;
      }
      if (!unconstrained.contains(arg.name.lexeme)) return true;
    }
    return false;
  }
}
