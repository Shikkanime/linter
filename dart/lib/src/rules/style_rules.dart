import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/token.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:analyzer/source/line_info.dart';

import '../config.dart';
import '../models.dart';

/// Reports `if`/`while`/`do-while` conditions in [unit] exceeding [config]
/// limits, using [lineInfo] and [filePath] for locations.
List<LintViolation> checkMaxConditionOperands({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required MaxConditionOperandsConfig config,
}) {
  if (!config.enabled || config.maxOperands <= 0) return const [];
  final visitor = _ConditionOperandsVisitor(lineInfo, filePath, config);
  unit.accept(visitor);
  return visitor.violations;
}

/// Reports consecutive simple `if (...) return <same>;` guards in [unit]
/// using [lineInfo], [filePath], and [config].
List<LintViolation> checkMergeableIfReturn({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required LinterConfig config,
}) {
  if (!config.mergeableIfReturn.enabled) return const [];
  final maxOps = config.maxConditionOperands.enabled
      ? config.maxConditionOperands.maxOperands
      : 0;
  final visitor = _MergeableIfReturnVisitor(lineInfo, filePath, maxOps);
  unit.accept(visitor);
  return visitor.violations;
}

/// Reports consecutive `.where(...).where(...)` calls in [unit] using
/// [lineInfo] and [filePath].
List<LintViolation> checkConsecutiveWhere({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
}) {
  final visitor = _ConsecutiveWhereVisitor(lineInfo, filePath);
  unit.accept(visitor);
  return visitor.violations;
}

/// Reports `.where((x) => x != null)` calls in [unit] using [lineInfo] and
/// [filePath].
List<LintViolation> checkWhereNotNull({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
}) {
  final visitor = _WhereNotNullVisitor(lineInfo, filePath);
  unit.accept(visitor);
  return visitor.violations;
}

/// Counts leaf boolean operands in a `&&` / `||` [expression] tree.
int countBooleanOperands(Expression expression) {
  final unwrapped = _unwrapParens(expression);
  if (unwrapped is BinaryExpression) {
    final op = unwrapped.operator.type;
    if (op == TokenType.AMPERSAND_AMPERSAND || op == TokenType.BAR_BAR) {
      return countBooleanOperands(unwrapped.leftOperand) +
          countBooleanOperands(unwrapped.rightOperand);
    }
  }
  return 1;
}

/// Unwraps surrounding parentheses around [expr].
Expression _unwrapParens(Expression expr) {
  var current = expr;
  while (current is ParenthesizedExpression) {
    current = current.expression;
  }
  return current;
}

class _ConditionOperandsVisitor extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final MaxConditionOperandsConfig config;
  final List<LintViolation> violations = [];

  _ConditionOperandsVisitor(this.lineInfo, this.filePath, this.config);

  /// Reports a violation if [condition] exceeds the configured operand limit.
  void _check(Expression condition) {
    final count = countBooleanOperands(condition);
    if (count <= config.maxOperands) return;
    final loc = lineInfo.getLocation(condition.offset);
    violations.add(
      LintViolation(
        rule: RuleIds.maxConditionOperands,
        filePath: filePath,
        line: loc.lineNumber,
        column: loc.columnNumber,
        offset: condition.offset,
        length: condition.length,
        message:
            'Condition has $count boolean operands '
            '(max ${config.maxOperands}).',
        correction: 'Extract a descriptive boolean variable or helper.',
      ),
    );
  }

  @override
  void visitIfStatement(IfStatement node) {
    if (node.caseClause == null) _check(node.expression);
    super.visitIfStatement(node);
  }

  @override
  void visitIfElement(IfElement node) {
    if (node.caseClause == null) _check(node.expression);
    super.visitIfElement(node);
  }

  @override
  void visitWhileStatement(WhileStatement node) {
    _check(node.condition);
    super.visitWhileStatement(node);
  }

  @override
  void visitDoStatement(DoStatement node) {
    _check(node.condition);
    super.visitDoStatement(node);
  }
}

class _MergeableIfReturnVisitor extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final int maxCombinedOperands;
  final List<LintViolation> violations = [];

  _MergeableIfReturnVisitor(
    this.lineInfo,
    this.filePath,
    this.maxCombinedOperands,
  );

  @override
  void visitBlock(Block node) {
    String? prevKey;
    var prevOps = 0;

    for (final stmt in node.statements) {
      final guard = _extractSimpleGuard(stmt);
      if (guard == null) {
        prevKey = null;
        prevOps = 0;
        continue;
      }
      final combined = prevOps + guard.operands;
      final canMerge =
          guard.returnKey == prevKey &&
          (maxCombinedOperands <= 0 || combined <= maxCombinedOperands);
      if (canMerge) {
        final loc = lineInfo.getLocation(stmt.offset);
        violations.add(
          LintViolation(
            rule: RuleIds.mergeableIfReturn,
            filePath: filePath,
            line: loc.lineNumber,
            column: loc.columnNumber,
            offset: stmt.offset,
            length: stmt.beginToken.length,
            message:
                'Consecutive "if" guards with identical return '
                'can be merged into a single condition.',
            correction: 'Combine both conditions with "||".',
          ),
        );
        prevOps = combined;
      } else {
        prevKey = guard.returnKey;
        prevOps = guard.operands;
      }
    }

    super.visitBlock(node);
  }

  /// Extracts a canonical return key and operand count if [stmt] is a guard.
  ({String returnKey, int operands})? _extractSimpleGuard(Statement stmt) {
    if (stmt is! IfStatement ||
        stmt.elseStatement != null ||
        stmt.caseClause != null) {
      return null;
    }
    final returnStmt = _unwrapSingleReturn(stmt.thenStatement);
    if (returnStmt == null) return null;
    final key = _canonicalReturnKey(returnStmt.expression);
    if (key == null) return null;
    return (returnKey: key, operands: countBooleanOperands(stmt.expression));
  }

  /// Returns the sole [ReturnStatement] inside [statement], or `null`.
  ReturnStatement? _unwrapSingleReturn(Statement statement) {
    if (statement is ReturnStatement) return statement;
    if (statement is Block && statement.statements.length == 1) {
      final only = statement.statements.first;
      if (only is ReturnStatement) return only;
    }
    return null;
  }

  /// Computes a canonical comparison key for a simple return [expr].
  String? _canonicalReturnKey(Expression? expr) {
    if (expr == null) return '__void__';
    final inner = _unwrapParens(expr);
    if (inner is NullLiteral) return 'null';
    if (inner is BooleanLiteral) return inner.value ? 'true' : 'false';
    if (inner is IntegerLiteral) return 'int:${inner.literal.lexeme}';
    if (inner is DoubleLiteral) return 'double:${inner.literal.lexeme}';
    if (inner is SimpleStringLiteral) return 'str:${inner.literal.lexeme}';
    if (inner is SimpleIdentifier) return 'id:${inner.name}';
    return null;
  }
}

class _ConsecutiveWhereVisitor extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final List<LintViolation> violations = [];

  _ConsecutiveWhereVisitor(this.lineInfo, this.filePath);

  @override
  void visitMethodInvocation(MethodInvocation node) {
    if (node.methodName.name == 'where' &&
        node.realTarget is MethodInvocation) {
      final prev = node.realTarget! as MethodInvocation;
      if (prev.methodName.name == 'where') {
        final loc = lineInfo.getLocation(node.methodName.offset);
        violations.add(
          LintViolation(
            rule: RuleIds.consecutiveWhere,
            filePath: filePath,
            line: loc.lineNumber,
            column: loc.columnNumber,
            offset: node.methodName.offset,
            length: node.methodName.length,
            message: 'Consecutive ".where()" calls can be combined into one.',
            correction: 'Merge both predicates with "&&".',
          ),
        );
      }
    }
    super.visitMethodInvocation(node);
  }
}

class _WhereNotNullVisitor extends RecursiveAstVisitor<void> {
  final LineInfo lineInfo;
  final String filePath;
  final List<LintViolation> violations = [];

  _WhereNotNullVisitor(this.lineInfo, this.filePath);

  @override
  void visitMethodInvocation(MethodInvocation node) {
    if (node.methodName.name == 'where' &&
        node.argumentList.arguments.length == 1) {
      final arg = node.argumentList.arguments.first;
      if (arg is FunctionExpression && _isNotNullPredicate(arg)) {
        final loc = lineInfo.getLocation(node.methodName.offset);
        violations.add(
          LintViolation(
            rule: RuleIds.whereNotNull,
            filePath: filePath,
            line: loc.lineNumber,
            column: loc.columnNumber,
            offset: node.methodName.offset,
            length: node.methodName.length,
            message: 'Use ".nonNulls" instead of ".where((x) => x != null)".',
            correction: 'Replace with ".nonNulls" or ".whereType<T>()".',
          ),
        );
      }
    }
    super.visitMethodInvocation(node);
  }

  /// Returns whether [fn] has the shape `(x) => x != null`.
  bool _isNotNullPredicate(FunctionExpression fn) {
    final params = fn.parameters?.parameters;
    if (params == null || params.length != 1) return false;
    final paramName = params.first.name?.lexeme;
    if (paramName == null) return false;

    final expr = _extractSingleReturnedExpr(fn.body);
    if (expr == null) return false;
    final inner = _unwrapParens(expr);
    if (inner is! BinaryExpression ||
        inner.operator.type != TokenType.BANG_EQ) {
      return false;
    }

    final left = _unwrapParens(inner.leftOperand);
    final right = _unwrapParens(inner.rightOperand);
    return (left is SimpleIdentifier &&
            left.name == paramName &&
            right is NullLiteral) ||
        (right is SimpleIdentifier &&
            right.name == paramName &&
            left is NullLiteral);
  }

  /// Extracts the sole returned expression from [body], or `null`.
  Expression? _extractSingleReturnedExpr(FunctionBody body) {
    if (body is ExpressionFunctionBody) return body.expression;
    if (body is BlockFunctionBody && body.block.statements.length == 1) {
      final only = body.block.statements.first;
      if (only is ReturnStatement) return only.expression;
    }
    return null;
  }
}
