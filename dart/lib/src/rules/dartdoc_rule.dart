import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/token.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:analyzer/source/line_info.dart';

import '../config.dart';
import '../models.dart';

final RegExp _javadocTagPattern = RegExp(
  r'(?:^|\s)(@(?:param|returns?|throws|exception|see)\b)',
);
final RegExp _inlineCodePattern = RegExp(r'`[^`]*`');
final RegExp _wildcardPattern = RegExp(r'^_+$');

/// Reports missing or non-compliant Dartdoc on declarations in [unit].
///
/// Uses [lineInfo] and [filePath] for violation locations and applies the
/// toggles defined in [config].
List<LintViolation> checkDartdoc({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required DartdocConfig config,
}) {
  if (!config.enabled || (config.excludeTestFiles && isTestPath(filePath))) {
    return const [];
  }

  final visitor = _DartdocVisitor(lineInfo, filePath, config);
  unit.accept(visitor);
  return visitor.violations;
}

class _DartdocVisitor extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final DartdocConfig config;
  final List<LintViolation> violations = [];

  _DartdocVisitor(this.lineInfo, this.filePath, this.config);

  /// Records a Dartdoc violation at [token] with [message] and [correction].
  void _report(Token token, String message, String correction) {
    final loc = lineInfo.getLocation(token.offset);
    violations.add(
      LintViolation(
        rule: RuleIds.dartdoc,
        filePath: filePath,
        line: loc.lineNumber,
        column: loc.columnNumber,
        offset: token.offset,
        length: token.length,
        message: message,
        correction: correction,
      ),
    );
  }

  /// Returns whether [metadata] includes an `@override` annotation.
  bool _hasOverride(NodeList<Annotation> metadata) =>
      metadata.any((a) => a.name.name == 'override');

  /// Returns whether a declaration named [name] must be documented.
  bool _shouldCheckName(String name) =>
      config.includePrivate || !name.startsWith('_');

  /// Returns whether [node] is declared inside a private enclosing type.
  bool _isInPrivateType(AstNode node) {
    final grandParent = node.parent?.parent;
    if (grandParent is ClassDeclaration) {
      return grandParent.namePart.typeName.lexeme.startsWith('_');
    }
    if (grandParent is EnumDeclaration) {
      return grandParent.namePart.typeName.lexeme.startsWith('_');
    }
    if (grandParent is ExtensionTypeDeclaration) {
      return grandParent.namePart.typeName.lexeme.startsWith('_');
    }
    if (grandParent is MixinDeclaration) {
      return grandParent.name.lexeme.startsWith('_');
    }
    if (grandParent is ExtensionDeclaration) {
      final name = grandParent.name?.lexeme;
      return name != null && name.startsWith('_');
    }
    return false;
  }

  /// Returns whether [setter] shares its name with a getter in the same type.
  bool _hasPairedGetter(MethodDeclaration setter) {
    final parent = setter.parent;
    if (parent is! ClassBody) return false;
    final targetName = setter.name.lexeme;
    for (final member in parent.members) {
      if (member is MethodDeclaration &&
          member.isGetter &&
          member.name.lexeme == targetName) {
        return true;
      }
    }
    return false;
  }

  /// Returns whether [comment] is a non-empty Dartdoc comment.
  bool _hasNonEmptyDoc(Comment? comment) {
    if (comment == null || comment.tokens.isEmpty) return false;
    final first = comment.tokens.first.lexeme;
    if (!first.startsWith('///') && !first.startsWith('/**')) return false;
    return _stripDocLines(comment).any((line) => line.trim().isNotEmpty);
  }

  /// Strips `///` and `/** */` comment markers from [comment] lines.
  List<String> _stripDocLines(Comment comment) {
    final lines = <String>[];
    for (final token in comment.tokens) {
      final raw = token.lexeme;
      if (raw.startsWith('///')) {
        lines.add(raw.replaceFirst(RegExp(r'^///\s?'), ''));
        continue;
      }
      final body = raw.replaceAll(RegExp(r'^/\*\*|\*/$'), '');
      for (final part in body.split('\n')) {
        lines.add(part.replaceFirst(RegExp(r'^\s*\*\s?'), ''));
      }
    }
    return lines;
  }

  /// Returns prose from [docLines] excluding fenced code blocks.
  String _proseWithoutCodeBlocks(List<String> docLines) {
    final buffer = StringBuffer();
    var inFence = false;
    for (final line in docLines) {
      if (line.trimLeft().startsWith('```')) {
        inFence = !inFence;
        continue;
      }
      if (!inFence) buffer.writeln(line);
    }
    return buffer.toString();
  }

  /// Validates [comment] style and optional [parameters] on [nameToken].
  void _validateDocContent(
    Token nameToken,
    Comment comment, {
    FormalParameterList? parameters,
  }) {
    final first = comment.tokens.first.lexeme;
    if (config.forbidBlockComments && first.startsWith('/**')) {
      _report(
        nameToken,
        'Use "///" doc comments instead of "/** ... */" on '
            '"${nameToken.lexeme}".',
        'Convert the block doc comment to consecutive /// lines.',
      );
    }

    final docLines = _stripDocLines(comment);
    final prose = _proseWithoutCodeBlocks(docLines);
    if (config.forbidJavadocTags) {
      _checkJavadocTags(nameToken, prose);
    }
    if (config.requireParams && parameters != null) {
      _checkParamReferences(nameToken, parameters, prose);
    }
  }

  /// Reports forbidden Javadoc tags found in [prose] for [nameToken].
  void _checkJavadocTags(Token nameToken, String prose) {
    final cleaned = prose.replaceAll(_inlineCodePattern, '');
    final match = _javadocTagPattern.firstMatch(cleaned);
    if (match == null) return;
    final tag = match.group(1)!;
    _report(
      nameToken,
      'Forbidden Javadoc tag "$tag" in Dartdoc on "${nameToken.lexeme}".',
      'Describe parameters, return values, and exceptions in prose '
          'using [name] links.',
    );
  }

  /// Verifies each parameter in [parameters] appears in [prose] for
  /// [nameToken].
  void _checkParamReferences(
    Token nameToken,
    FormalParameterList parameters,
    String prose,
  ) {
    final missing = <String>[];
    for (final param in parameters.parameters) {
      final name = param.name?.lexeme;
      if (name == null || _wildcardPattern.hasMatch(name)) continue;
      final pattern = RegExp('\\[${RegExp.escape(name)}(?:\\.|\\])');
      if (!pattern.hasMatch(prose)) missing.add('[$name]');
    }
    if (missing.isEmpty) return;
    _report(
      nameToken,
      'Dartdoc on "${nameToken.lexeme}" is missing parameter reference(s): '
          '${missing.join(', ')}.',
      'Reference each parameter in prose using [paramName].',
    );
  }

  /// Validates Dartdoc on a type [label] named [nameToken] with
  /// [documentationComment].
  void _checkType({
    required Token nameToken,
    required Comment? documentationComment,
    required String label,
  }) {
    if (!config.requireOnPublicTypes) return;
    final doc = documentationComment;
    final isPublic = !nameToken.lexeme.startsWith('_');
    if (doc != null && _hasNonEmptyDoc(doc)) {
      _validateDocContent(nameToken, doc);
      return;
    }
    if (!isPublic) return;
    _report(
      nameToken,
      'Missing Dartdoc comment on $label "${nameToken.lexeme}".',
      'Add a concise /// documentation comment.',
    );
  }

  /// Validates Dartdoc on callable [label] named [nameToken] using
  /// [documentationComment], [metadata], and [parameters].
  void _checkCallable({
    required Token nameToken,
    required Comment? documentationComment,
    required NodeList<Annotation> metadata,
    required FormalParameterList? parameters,
    required String label,
  }) {
    if (_hasOverride(metadata) || !_shouldCheckName(nameToken.lexeme)) return;
    final doc = documentationComment;
    if (doc == null || !_hasNonEmptyDoc(doc)) {
      _report(
        nameToken,
        'Missing Dartdoc comment on $label "${nameToken.lexeme}".',
        'Add a concise /// documentation comment.',
      );
      return;
    }
    _validateDocContent(nameToken, doc, parameters: parameters);
  }

  /// Validates Dartdoc on a field or variable [label] with
  /// [documentationComment], [metadata], [variables], and [inPrivateType].
  void _checkVariableDeclaration({
    required Comment? documentationComment,
    required NodeList<Annotation> metadata,
    required NodeList<VariableDeclaration> variables,
    required String label,
    required bool inPrivateType,
  }) {
    if (config.forbidOnProperties) {
      if (documentationComment == null) return;
      final token = variables.first.name;
      _report(
        token,
        'Dartdoc comments are forbidden on $label "${token.lexeme}".',
        'Remove the documentation comment or document the class instead.',
      );
      return;
    }
    if (!config.requireOnPublicFields ||
        inPrivateType ||
        _hasOverride(metadata)) {
      return;
    }

    final publicVar = _firstPublicVariable(variables);
    if (publicVar == null) return;
    if (documentationComment == null ||
        !_hasNonEmptyDoc(documentationComment)) {
      _report(
        publicVar,
        'Missing Dartdoc comment on $label "${publicVar.lexeme}".',
        'Add a concise /// documentation comment.',
      );
      return;
    }
    _validateDocContent(publicVar, documentationComment);
  }

  /// Returns the first public variable name token in [variables], or `null`.
  Token? _firstPublicVariable(NodeList<VariableDeclaration> variables) {
    for (final v in variables) {
      if (!v.name.lexeme.startsWith('_')) return v.name;
    }
    return null;
  }

  @override
  void visitClassDeclaration(ClassDeclaration node) {
    _checkType(
      nameToken: node.namePart.typeName,
      documentationComment: node.documentationComment,
      label: 'class',
    );
    super.visitClassDeclaration(node);
  }

  @override
  void visitEnumDeclaration(EnumDeclaration node) {
    _checkType(
      nameToken: node.namePart.typeName,
      documentationComment: node.documentationComment,
      label: 'enum',
    );
    super.visitEnumDeclaration(node);
  }

  @override
  void visitMixinDeclaration(MixinDeclaration node) {
    _checkType(
      nameToken: node.name,
      documentationComment: node.documentationComment,
      label: 'mixin',
    );
    super.visitMixinDeclaration(node);
  }

  @override
  void visitExtensionDeclaration(ExtensionDeclaration node) {
    final name = node.name;
    if (name != null) {
      _checkType(
        nameToken: name,
        documentationComment: node.documentationComment,
        label: 'extension',
      );
    }
    super.visitExtensionDeclaration(node);
  }

  @override
  void visitExtensionTypeDeclaration(ExtensionTypeDeclaration node) {
    _checkType(
      nameToken: node.namePart.typeName,
      documentationComment: node.documentationComment,
      label: 'extension type',
    );
    super.visitExtensionTypeDeclaration(node);
  }

  @override
  void visitGenericTypeAlias(GenericTypeAlias node) {
    _checkType(
      nameToken: node.name,
      documentationComment: node.documentationComment,
      label: 'typedef',
    );
    super.visitGenericTypeAlias(node);
  }

  @override
  void visitFunctionTypeAlias(FunctionTypeAlias node) {
    _checkType(
      nameToken: node.name,
      documentationComment: node.documentationComment,
      label: 'typedef',
    );
    super.visitFunctionTypeAlias(node);
  }

  @override
  void visitFunctionDeclaration(FunctionDeclaration node) {
    if (node.parent is! CompilationUnit || node.name.lexeme == 'main') return;
    final label = node.isGetter
        ? 'getter'
        : node.isSetter
        ? 'setter'
        : 'function';
    _checkCallable(
      nameToken: node.name,
      documentationComment: node.documentationComment,
      metadata: node.metadata,
      parameters: node.isGetter ? null : node.functionExpression.parameters,
      label: label,
    );
  }

  @override
  void visitMethodDeclaration(MethodDeclaration node) {
    if (node.isSetter && _hasPairedGetter(node)) return;
    final label = node.isGetter
        ? 'getter'
        : node.isSetter
        ? 'setter'
        : node.isOperator
        ? 'operator'
        : 'method';
    _checkCallable(
      nameToken: node.name,
      documentationComment: node.documentationComment,
      metadata: node.metadata,
      parameters: node.isGetter ? null : node.parameters,
      label: label,
    );
  }

  @override
  void visitConstructorDeclaration(ConstructorDeclaration node) {
    final name = node.name?.lexeme;
    final skip = name == null
        ? _isInPrivateType(node)
        : !_shouldCheckName(name);
    if (skip || _hasOverride(node.metadata)) return;

    final token = node.name ?? node.typeName?.beginToken ?? node.beginToken;
    final doc = node.documentationComment;
    if (doc == null || !_hasNonEmptyDoc(doc)) {
      _report(
        token,
        'Missing Dartdoc comment on constructor.',
        'Add a concise /// documentation comment.',
      );
      return;
    }
    _validateDocContent(token, doc, parameters: node.parameters);
  }

  @override
  void visitFieldDeclaration(FieldDeclaration node) {
    _checkVariableDeclaration(
      documentationComment: node.documentationComment,
      metadata: node.metadata,
      variables: node.fields.variables,
      label: 'field',
      inPrivateType: _isInPrivateType(node),
    );
  }

  @override
  void visitTopLevelVariableDeclaration(TopLevelVariableDeclaration node) {
    _checkVariableDeclaration(
      documentationComment: node.documentationComment,
      metadata: node.metadata,
      variables: node.variables.variables,
      label: 'top-level variable',
      inPrivateType: false,
    );
  }
}
