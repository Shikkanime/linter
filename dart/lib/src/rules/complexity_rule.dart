import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/token.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:analyzer/source/line_info.dart';

import '../config.dart';
import '../models.dart';

const Set<String> _testCallbackFunctions = {
  'group',
  'test',
  'testWidgets',
  'setUp',
  'tearDown',
  'setUpAll',
  'tearDownAll',
};

/// Computes Sonar S3776 cognitive complexity violations for [unit] using
/// [lineInfo], [filePath], and [config].
List<LintViolation> checkCognitiveComplexity({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required ComplexityConfig config,
}) {
  if (!config.enabled) return const [];
  final isTest = isTestPath(filePath);
  final collector = _DeclarationCollector(
    lineInfo: lineInfo,
    filePath: filePath,
    config: config,
    splitTestCallbacks: config.splitTestCallbacks && isTest,
  );
  unit.accept(collector);
  return collector.violations;
}

class _DeclarationCollector extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final ComplexityConfig config;
  final bool splitTestCallbacks;
  final List<LintViolation> violations = [];
  String? _currentTypeName;

  _DeclarationCollector({
    required this.lineInfo,
    required this.filePath,
    required this.config,
    required this.splitTestCallbacks,
  });

  /// Scores [nodes] for [displayName] (self-recursive target [selfName]) and
  /// records a violation at [nameToken] when exceeding the configured limit.
  void _checkBody({
    required String displayName,
    required String? selfName,
    required Token nameToken,
    required List<AstNode> nodes,
  }) {
    final scorer = _BodyScorer(
      lineInfo: lineInfo,
      currentFunctionName: selfName,
      splitTestCallbacks: splitTestCallbacks,
      onNestedTestCallback: _checkTestCallback,
    );
    for (final node in nodes) {
      node.accept(scorer);
    }
    final score = scorer.totalScore;
    if (score <= config.maxComplexity) return;

    final loc = lineInfo.getLocation(nameToken.offset);
    violations.add(
      LintViolation(
        rule: RuleIds.cognitiveComplexity,
        filePath: filePath,
        line: loc.lineNumber,
        column: loc.columnNumber,
        offset: nameToken.offset,
        length: nameToken.length,
        message:
            'Cognitive complexity of "$displayName" is $score '
            '(max ${config.maxComplexity}).',
        correction: 'Extract helper functions or reduce nesting.',
        increments: List.unmodifiable(scorer.increments),
      ),
    );
  }

  /// Scores a test [callback] passed to [callName] as an independent scope.
  void _checkTestCallback(String callName, FunctionExpression callback) {
    _checkBody(
      displayName: '$callName callback',
      selfName: null,
      nameToken: callback.beginToken,
      nodes: [callback.body],
    );
  }

  @override
  void visitClassDeclaration(ClassDeclaration node) {
    final prev = _currentTypeName;
    _currentTypeName = node.namePart.typeName.lexeme;
    super.visitClassDeclaration(node);
    _currentTypeName = prev;
  }

  @override
  void visitEnumDeclaration(EnumDeclaration node) {
    final prev = _currentTypeName;
    _currentTypeName = node.namePart.typeName.lexeme;
    super.visitEnumDeclaration(node);
    _currentTypeName = prev;
  }

  @override
  void visitMixinDeclaration(MixinDeclaration node) {
    final prev = _currentTypeName;
    _currentTypeName = node.name.lexeme;
    super.visitMixinDeclaration(node);
    _currentTypeName = prev;
  }

  @override
  void visitExtensionDeclaration(ExtensionDeclaration node) {
    final prev = _currentTypeName;
    _currentTypeName = node.name?.lexeme ?? '<extension>';
    super.visitExtensionDeclaration(node);
    _currentTypeName = prev;
  }

  @override
  void visitExtensionTypeDeclaration(ExtensionTypeDeclaration node) {
    final prev = _currentTypeName;
    _currentTypeName = node.namePart.typeName.lexeme;
    super.visitExtensionTypeDeclaration(node);
    _currentTypeName = prev;
  }

  @override
  void visitFunctionDeclaration(FunctionDeclaration node) {
    if (node.parent is! CompilationUnit) return;
    final name = node.name.lexeme;
    _checkBody(
      displayName: name,
      selfName: name,
      nameToken: node.name,
      nodes: [node.functionExpression.body],
    );
  }

  @override
  void visitMethodDeclaration(MethodDeclaration node) {
    final name = node.name.lexeme;
    final display = _currentTypeName != null ? '$_currentTypeName.$name' : name;
    _checkBody(
      displayName: display,
      selfName: name,
      nameToken: node.name,
      nodes: [node.body],
    );
  }

  @override
  void visitConstructorDeclaration(ConstructorDeclaration node) {
    final ctorName = node.name?.lexeme;
    final typeName = _currentTypeName ?? '<ctor>';
    final display = ctorName != null ? '$typeName.$ctorName' : '$typeName()';
    final nameToken = node.name ?? node.typeName?.beginToken ?? node.beginToken;
    _checkBody(
      displayName: display,
      selfName: null,
      nameToken: nameToken,
      nodes: [...node.initializers, node.body],
    );
  }
}

class _BodyScorer extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  String? currentFunctionName;
  final bool splitTestCallbacks;
  final void Function(String callName, FunctionExpression callback)
  onNestedTestCallback;

  int _nesting = 0;
  TokenType? _lastBoolOp;
  final List<ComplexityIncrement> increments = [];

  _BodyScorer({
    required this.lineInfo,
    required this.currentFunctionName,
    required this.splitTestCallbacks,
    required this.onNestedTestCallback,
  });

  /// Total cognitive complexity score across all recorded increments.
  int get totalScore => increments.fold(0, (sum, i) => sum + i.weight);

  /// Records an increment at [token] with [reason] and optional [nesting].
  void _add(Token token, String reason, {int nesting = 0}) {
    final loc = lineInfo.getLocation(token.offset);
    increments.add(
      ComplexityIncrement(
        line: loc.lineNumber,
        offset: token.offset,
        length: token.length,
        reason: reason,
        nesting: nesting,
      ),
    );
  }

  /// Runs [fn] with an isolated boolean operator chain state.
  void _withFreshBoolChain(void Function() fn) {
    final saved = _lastBoolOp;
    _lastBoolOp = null;
    try {
      fn();
    } finally {
      _lastBoolOp = saved;
    }
  }

  /// Runs [fn] with nesting depth incremented by one.
  void _withNesting(void Function() fn) {
    _nesting++;
    try {
      fn();
    } finally {
      _nesting--;
    }
  }

  /// Visits an optional [condition] at current depth and [body] nested deeper.
  void _scoreConditionAndBody(AstNode? condition, AstNode body) {
    if (condition != null) _withFreshBoolChain(() => condition.accept(this));
    _withNesting(() => _withFreshBoolChain(() => body.accept(this)));
  }

  @override
  void visitIfStatement(IfStatement node) =>
      _scoreIfStatement(node, isElseIf: false);

  /// Scores an `if` statement [node], treating `else if` flat when [isElseIf].
  void _scoreIfStatement(IfStatement node, {required bool isElseIf}) {
    _add(
      node.ifKeyword,
      isElseIf ? 'else if' : 'if',
      nesting: isElseIf ? 0 : _nesting,
    );
    _withFreshBoolChain(() {
      node.expression.accept(this);
      node.caseClause?.accept(this);
    });
    _withNesting(
      () => _withFreshBoolChain(() => node.thenStatement.accept(this)),
    );
    final elseStmt = node.elseStatement;
    if (elseStmt == null) return;
    if (elseStmt is IfStatement) {
      _scoreIfStatement(elseStmt, isElseIf: true);
    } else {
      _add(node.elseKeyword!, 'else');
      _withNesting(() => _withFreshBoolChain(() => elseStmt.accept(this)));
    }
  }

  @override
  void visitIfElement(IfElement node) => _scoreIfElement(node, isElseIf: false);

  /// Scores a collection `if` element [node], flat when [isElseIf] is `true`.
  void _scoreIfElement(IfElement node, {required bool isElseIf}) {
    _add(
      node.ifKeyword,
      isElseIf ? 'else if' : 'if',
      nesting: isElseIf ? 0 : _nesting,
    );
    _withFreshBoolChain(() {
      node.expression.accept(this);
      node.caseClause?.accept(this);
    });
    _withNesting(
      () => _withFreshBoolChain(() => node.thenElement.accept(this)),
    );
    final elseEl = node.elseElement;
    if (elseEl == null) return;
    if (elseEl is IfElement) {
      _scoreIfElement(elseEl, isElseIf: true);
    } else {
      _add(node.elseKeyword!, 'else');
      _withNesting(() => _withFreshBoolChain(() => elseEl.accept(this)));
    }
  }

  @override
  void visitForStatement(ForStatement node) {
    _add(node.forKeyword, 'for', nesting: _nesting);
    _scoreConditionAndBody(node.forLoopParts, node.body);
  }

  @override
  void visitForElement(ForElement node) {
    _add(node.forKeyword, 'for', nesting: _nesting);
    _scoreConditionAndBody(node.forLoopParts, node.body);
  }

  @override
  void visitWhileStatement(WhileStatement node) {
    _add(node.whileKeyword, 'while', nesting: _nesting);
    _scoreConditionAndBody(node.condition, node.body);
  }

  @override
  void visitDoStatement(DoStatement node) {
    _add(node.doKeyword, 'do-while', nesting: _nesting);
    _withNesting(() => _withFreshBoolChain(() => node.body.accept(this)));
    _withFreshBoolChain(() => node.condition.accept(this));
  }

  @override
  void visitSwitchStatement(SwitchStatement node) {
    _add(node.switchKeyword, 'switch', nesting: _nesting);
    _withFreshBoolChain(() => node.expression.accept(this));
    _withNesting(() {
      for (final member in node.members) {
        _withFreshBoolChain(() => member.accept(this));
      }
    });
  }

  @override
  void visitSwitchExpression(SwitchExpression node) {
    _add(node.switchKeyword, 'switch', nesting: _nesting);
    _withFreshBoolChain(() => node.expression.accept(this));
    _withNesting(() {
      for (final c in node.cases) {
        _withFreshBoolChain(() => c.accept(this));
      }
    });
  }

  @override
  void visitCatchClause(CatchClause node) {
    _add(node.catchKeyword ?? node.beginToken, 'catch', nesting: _nesting);
    _withNesting(() => _withFreshBoolChain(() => node.body.accept(this)));
  }

  @override
  void visitConditionalExpression(ConditionalExpression node) {
    _add(node.question, '?:', nesting: _nesting);
    _withFreshBoolChain(() => node.condition.accept(this));
    _withNesting(() {
      _withFreshBoolChain(() => node.thenExpression.accept(this));
      _withFreshBoolChain(() => node.elseExpression.accept(this));
    });
  }

  @override
  void visitBreakStatement(BreakStatement node) {
    if (node.label != null) {
      _add(node.breakKeyword, 'break ${node.label!.name}');
    }
  }

  @override
  void visitContinueStatement(ContinueStatement node) {
    if (node.label != null) {
      _add(node.continueKeyword, 'continue ${node.label!.name}');
    }
  }

  @override
  void visitBinaryExpression(BinaryExpression node) {
    final op = node.operator.type;
    if (op == TokenType.AMPERSAND_AMPERSAND || op == TokenType.BAR_BAR) {
      node.leftOperand.accept(this);
      if (_lastBoolOp != op) {
        _add(node.operator, node.operator.lexeme);
        _lastBoolOp = op;
      }
      node.rightOperand.accept(this);
      return;
    }
    _withFreshBoolChain(() {
      node.leftOperand.accept(this);
      node.rightOperand.accept(this);
    });
  }

  @override
  void visitPrefixExpression(PrefixExpression node) {
    if (node.operator.type == TokenType.BANG) {
      _withFreshBoolChain(() => node.operand.accept(this));
      return;
    }
    super.visitPrefixExpression(node);
  }

  @override
  void visitMethodInvocation(MethodInvocation node) {
    final name = node.methodName.name;
    final isSelfCall =
        currentFunctionName != null &&
        name == currentFunctionName &&
        (node.realTarget == null || node.realTarget is ThisExpression);
    if (isSelfCall) _add(node.methodName.token, 'recursion');

    if (splitTestCallbacks &&
        node.realTarget == null &&
        _testCallbackFunctions.contains(name)) {
      _visitTestInvocation(name, node.argumentList);
      return;
    }

    _withFreshBoolChain(() {
      node.target?.accept(this);
      node.argumentList.accept(this);
    });
  }

  /// Visits [args] of test call [name], splitting function callback scopes.
  void _visitTestInvocation(String name, ArgumentList args) {
    for (final arg in args.arguments) {
      if (arg is FunctionExpression) {
        onNestedTestCallback(name, arg);
      } else {
        _withFreshBoolChain(() => arg.accept(this));
      }
    }
  }

  @override
  void visitFunctionExpression(FunctionExpression node) {
    _withNesting(() => _withFreshBoolChain(() => node.body.accept(this)));
  }

  @override
  void visitFunctionDeclarationStatement(FunctionDeclarationStatement node) {
    final savedName = currentFunctionName;
    currentFunctionName = node.functionDeclaration.name.lexeme;
    try {
      _withNesting(
        () => _withFreshBoolChain(
          () => node.functionDeclaration.functionExpression.body.accept(this),
        ),
      );
    } finally {
      currentFunctionName = savedName;
    }
  }
}
