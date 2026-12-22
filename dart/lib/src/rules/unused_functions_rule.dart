import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:analyzer/source/line_info.dart';

import '../config.dart';
import '../models.dart';

/// Declaration metadata gathered while scanning a compilation unit.
class FunctionDeclarationInfo {
  /// Declared identifier name.
  final String name;

  /// Relative POSIX path where the declaration lives.
  final String filePath;

  /// One-based line number.
  final int line;

  /// One-based column number.
  final int column;

  /// Character offset of the name token.
  final int offset;

  /// Character length of the name token.
  final int length;

  /// Whether this is a private (`_name`) declaration.
  final bool isPrivate;

  /// Whether the declaration is a class/mixin/extension method rather than top-level.
  final bool isMethod;

  /// Creates a [FunctionDeclarationInfo] with [name], [filePath], [line],
  /// [column], [offset], [length], [isPrivate], and [isMethod].
  const FunctionDeclarationInfo({
    required this.name,
    required this.filePath,
    required this.line,
    required this.column,
    required this.offset,
    required this.length,
    required this.isPrivate,
    required this.isMethod,
  });
}

/// Declarations and identifier usages extracted from a single file.
class FileUsageData {
  /// Relative POSIX path of the scanned file.
  final String filePath;

  /// Whether the file contains `part` or `part of` directives.
  final bool usesParts;

  /// Eligible function and method declarations in this file.
  final List<FunctionDeclarationInfo> declarations;

  /// Identifier names referenced outside a declaration of the same name.
  final Set<String> externalReferences;

  /// Creates a [FileUsageData] for [filePath] with [usesParts],
  /// [declarations], and [externalReferences].
  const FileUsageData({
    required this.filePath,
    required this.usesParts,
    required this.declarations,
    required this.externalReferences,
  });
}

/// Collects function declarations and non-self references from [unit] using
/// [lineInfo] and [filePath].
FileUsageData collectDeclarationsAndUsages({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
}) {
  final usesParts = unit.directives.any(
    (d) => d is PartDirective || d is PartOfDirective,
  );
  final collector = _UsageCollector(lineInfo, filePath);
  unit.accept(collector);
  return FileUsageData(
    filePath: filePath,
    usesParts: usesParts,
    declarations: collector.declarations,
    externalReferences: collector.references,
  );
}

/// Evaluates unused private (and optionally public) functions across [files]
/// according to [config].
List<LintViolation> evaluateUnusedFunctions({
  required List<FileUsageData> files,
  required UnusedFunctionsConfig config,
}) {
  if (!config.enabled) return const [];
  final allRefs = <String>{
    for (final file in files) ...file.externalReferences,
  };
  final violations = <LintViolation>[];
  for (final file in files) {
    _collectUnusedForFile(file, allRefs, config, violations);
  }
  return violations;
}

/// Appends unused declaration violations for [file] to [violations] using
/// [allRefs] and [config].
void _collectUnusedForFile(
  FileUsageData file,
  Set<String> allRefs,
  UnusedFunctionsConfig config,
  List<LintViolation> violations,
) {
  final isTest = isTestPath(file.filePath);
  final skipPublic =
      !config.checkPublic ||
      isTest ||
      matchesAnyGlob(file.filePath, config.excludedPaths);
  for (final decl in file.declarations) {
    if (_isDeclarationUsed(decl, file, allRefs)) continue;
    if (!decl.isPrivate && skipPublic) continue;
    violations.add(_unusedViolation(decl));
  }
}

/// Builds a [LintViolation] describing unused declaration [decl].
LintViolation _unusedViolation(FunctionDeclarationInfo decl) {
  final scope = decl.isPrivate ? 'private' : 'public';
  final kind = decl.isMethod ? 'method' : 'function';
  return LintViolation(
    rule: RuleIds.unusedFunctions,
    filePath: decl.filePath,
    line: decl.line,
    column: decl.column,
    offset: decl.offset,
    length: decl.length,
    message: 'Unused $scope $kind "${decl.name}".',
    correction: 'Remove it or verify it is referenced.',
  );
}

/// Checks file-local unused private functions in [unit] at [filePath] using
/// [lineInfo] and [config].
List<LintViolation> checkUnusedPrivateFunctions({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required UnusedFunctionsConfig config,
}) {
  if (!config.enabled) return const [];
  final data = collectDeclarationsAndUsages(
    unit: unit,
    lineInfo: lineInfo,
    filePath: filePath,
  );
  if (data.usesParts) return const [];
  return evaluateUnusedFunctions(
    files: [data],
    config: UnusedFunctionsConfig(
      enabled: true,
      checkPublic: false,
      excludedPaths: config.excludedPaths,
    ),
  );
}

/// Returns whether [decl] in [file] is referenced in [allRefs] or locally.
bool _isDeclarationUsed(
  FunctionDeclarationInfo decl,
  FileUsageData file,
  Set<String> allRefs,
) {
  if (decl.isPrivate && !file.usesParts) {
    return file.externalReferences.contains(decl.name);
  }
  return allRefs.contains(decl.name);
}

class _UsageCollector extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final List<FunctionDeclarationInfo> declarations = [];
  final Set<String> references = {};
  String? _activeFunctionName;
  bool _inAbstractType = false;

  _UsageCollector(this.lineInfo, this.filePath);

  /// Records a declaration named [name] at [offset]..[length] ([isMethod]).
  void _recordDeclaration(String name, int offset, int length, bool isMethod) {
    final loc = lineInfo.getLocation(offset);
    declarations.add(
      FunctionDeclarationInfo(
        name: name,
        filePath: filePath,
        line: loc.lineNumber,
        column: loc.columnNumber,
        offset: offset,
        length: length,
        isPrivate: name.startsWith('_'),
        isMethod: isMethod,
      ),
    );
  }

  /// Visits [body] with [name] set as the active self-recursive function.
  void _visitBodyWithSelfName(String name, AstNode body) {
    final prev = _activeFunctionName;
    _activeFunctionName = name;
    try {
      body.accept(this);
    } finally {
      _activeFunctionName = prev;
    }
  }

  /// Returns whether [metadata] contains an `@override` annotation.
  bool _isOverride(NodeList<Annotation> metadata) =>
      metadata.any((a) => a.name.name == 'override');

  @override
  void visitClassDeclaration(ClassDeclaration node) {
    final prev = _inAbstractType;
    _inAbstractType = node.abstractKeyword != null;
    try {
      super.visitClassDeclaration(node);
    } finally {
      _inAbstractType = prev;
    }
  }

  /// Returns whether top-level function [node] is eligible for unused checks.
  bool _isTrackableTopLevel(FunctionDeclaration node) {
    final name = node.name.lexeme;
    if (node.parent is! CompilationUnit || name == 'main') return false;
    return !node.isGetter && !node.isSetter;
  }

  /// Returns whether method [node] is eligible for unused checks.
  bool _isTrackableMethod(MethodDeclaration node) {
    if (_inAbstractType || node.externalKeyword != null) return false;
    if (node.isOperator || !node.isComplete) return false;
    if (node.isGetter || node.isSetter) return false;
    return !_isOverride(node.metadata);
  }

  @override
  void visitFunctionDeclaration(FunctionDeclaration node) {
    final name = node.name.lexeme;
    if (_isTrackableTopLevel(node)) {
      _recordDeclaration(name, node.name.offset, node.name.length, false);
    }
    _visitBodyWithSelfName(name, node.functionExpression.body);
  }

  @override
  void visitMethodDeclaration(MethodDeclaration node) {
    final name = node.name.lexeme;
    if (_isTrackableMethod(node)) {
      _recordDeclaration(name, node.name.offset, node.name.length, true);
    }
    _visitBodyWithSelfName(name, node.body);
  }

  @override
  void visitSimpleIdentifier(SimpleIdentifier node) {
    final name = node.name;
    if (name == _activeFunctionName || node.inDeclarationContext()) return;
    references.add(name);
  }
}
