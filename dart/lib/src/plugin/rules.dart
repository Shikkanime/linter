import 'package:analyzer/analysis_rule/analysis_rule.dart';
import 'package:analyzer/analysis_rule/rule_context.dart';
import 'package:analyzer/analysis_rule/rule_visitor_registry.dart';
import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';
import 'package:analyzer/error/error.dart';

import '../config.dart';
import '../models.dart';
import '../rules/complexity_rule.dart';
import '../rules/constant_order_rule.dart';
import '../rules/conventions_rule.dart';
import '../rules/dartdoc_rule.dart';
import '../rules/file_length_rule.dart';
import '../rules/same_module_extension_rule.dart';
import '../rules/style_rules.dart';
import '../rules/unused_functions_rule.dart';
import 'config_cache.dart';

/// Base adapter bridging shared AST rule functions to `analysis_server_plugin`.
abstract class DartLinterAnalysisRule extends AnalysisRule {
  /// Shared configuration cache owned by the plugin instance.
  final PluginConfigCache configCache;

  /// Creates a [DartLinterAnalysisRule] with [name], [description], and
  /// shared [configCache].
  DartLinterAnalysisRule({
    required super.name,
    required super.description,
    required this.configCache,
  });

  @override
  bool get canUseParsedResult => true;

  /// Evaluates this rule on [unit] using [unitContext], [config], and
  /// [relativePath].
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  });

  @override
  void registerNodeProcessors(
    RuleVisitorRegistry registry,
    RuleContext context,
  ) {
    registry.addCompilationUnit(this, _UnitProcessor(this, context));
  }
}

class _UnitProcessor extends SimpleAstVisitor<void> {
  final DartLinterAnalysisRule rule;
  final RuleContext context;

  _UnitProcessor(this.rule, this.context);

  @override
  void visitCompilationUnit(CompilationUnit node) {
    final unitContext = context.currentUnit;
    if (unitContext == null) return;
    final resolved = rule.configCache.resolve(unitContext.file.path);
    if (resolved.config.isExcluded(resolved.relativePath)) return;

    final violations = rule.evaluateUnit(
      unit: node,
      unitContext: unitContext,
      config: resolved.config,
      relativePath: resolved.relativePath,
    );
    for (final v in violations) {
      rule.reportAtOffset(v.offset, v.length, arguments: [v.message]);
    }
  }
}

/// Plugin rule enforcing Sonar S3776 cognitive complexity limits.
class CognitiveComplexityAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.cognitiveComplexity,
    '{0}',
    severity: DiagnosticSeverity.WARNING,
  );

  /// Creates a [CognitiveComplexityAnalysisRule] backed by [cache].
  CognitiveComplexityAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.cognitiveComplexity,
        description: 'Enforces maximum Sonar S3776 cognitive complexity.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkCognitiveComplexity(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    config: config.complexity,
  );
}

/// Plugin rule enforcing maximum boolean operands in conditions.
class MaxConditionOperandsAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.maxConditionOperands,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [MaxConditionOperandsAnalysisRule] backed by [cache].
  MaxConditionOperandsAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.maxConditionOperands,
        description: 'Limits boolean operands in a single condition.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkMaxConditionOperands(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    config: config.maxConditionOperands,
  );
}

/// Plugin rule flagging consecutive mergeable `if (...) return` guards.
class MergeableIfReturnAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.mergeableIfReturn,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [MergeableIfReturnAnalysisRule] backed by [cache].
  MergeableIfReturnAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.mergeableIfReturn,
        description: 'Merges consecutive simple if-return guards.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkMergeableIfReturn(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    config: config,
  );
}

/// Plugin rule flagging consecutive `.where().where()` calls.
class ConsecutiveWhereAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.consecutiveWhere,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [ConsecutiveWhereAnalysisRule] backed by [cache].
  ConsecutiveWhereAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.consecutiveWhere,
        description: 'Combines consecutive .where() calls.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) {
    if (!config.consecutiveWhere.enabled) return const [];
    return checkConsecutiveWhere(
      unit: unit,
      lineInfo: unit.lineInfo,
      filePath: relativePath,
    );
  }
}

/// Plugin rule flagging `.where((x) => x != null)`.
class WhereNotNullAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.whereNotNull,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [WhereNotNullAnalysisRule] backed by [cache].
  WhereNotNullAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.whereNotNull,
        description: 'Suggests .nonNulls instead of .where((x) => x != null).',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) {
    if (!config.whereNotNull.enabled) return const [];
    return checkWhereNotNull(
      unit: unit,
      lineInfo: unit.lineInfo,
      filePath: relativePath,
    );
  }
}

/// Plugin rule checking constant declaration placement.
class ConstantOrderAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.constantOrder,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [ConstantOrderAnalysisRule] backed by [cache].
  ConstantOrderAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.constantOrder,
        description: 'Ensures constants appear before non-const members.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) {
    if (!config.constantOrder.enabled) return const [];
    return checkConstantOrder(
      unit: unit,
      lineInfo: unit.lineInfo,
      filePath: relativePath,
    );
  }
}

/// Plugin rule checking Dartdoc presence and rules.
class DartdocAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.dartdoc,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [DartdocAnalysisRule] backed by [cache].
  DartdocAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.dartdoc,
        description: 'Checks Dartdoc completeness on declarations.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkDartdoc(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    config: config.dartdoc,
  );
}

/// Plugin rule checking file-local unused private functions.
class UnusedPrivateFunctionsAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.unusedFunctions,
    '{0}',
    severity: DiagnosticSeverity.WARNING,
  );

  /// Creates an [UnusedPrivateFunctionsAnalysisRule] backed by [cache].
  UnusedPrivateFunctionsAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.unusedFunctions,
        description: 'Detects unused private functions and methods.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkUnusedPrivateFunctions(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    config: config.unusedFunctions,
  );
}

/// Plugin rule enforcing maximum effective line counts per source file.
class MaxFileLinesAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.maxFileLines,
    '{0}',
    severity: DiagnosticSeverity.WARNING,
  );

  /// Creates a [MaxFileLinesAnalysisRule] backed by [cache].
  MaxFileLinesAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.maxFileLines,
        description: 'Limits effective code lines per Dart file.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkMaxFileLines(
    content: unitContext.content,
    filePath: relativePath,
    config: config.maxFileLines,
  );
}

/// Plugin rule flagging extensions targeting types declared in the same module.
class SameModuleExtensionAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.sameModuleExtension,
    '{0}',
    severity: DiagnosticSeverity.WARNING,
  );

  /// Creates a [SameModuleExtensionAnalysisRule] backed by [cache].
  SameModuleExtensionAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.sameModuleExtension,
        description:
            'Forbids extensions targeting types declared in the same module.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkSameModuleExtensionsInUnit(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    absoluteFilePath: unitContext.file.path,
    config: config.sameModuleExtension,
  );
}

/// Plugin rule checking project conventions defined in `dart_linter.yaml`.
class ConventionsAnalysisRule extends DartLinterAnalysisRule {
  static const LintCode _code = LintCode(
    RuleIds.conventions,
    '{0}',
    severity: DiagnosticSeverity.INFO,
  );

  /// Creates a [ConventionsAnalysisRule] backed by [cache].
  ConventionsAnalysisRule(PluginConfigCache cache)
    : super(
        name: RuleIds.conventions,
        description: 'Checks project conventions from dart_linter.yaml.',
        configCache: cache,
      );

  @override
  DiagnosticCode get diagnosticCode => _code;

  @override
  List<LintViolation> evaluateUnit({
    required CompilationUnit unit,
    required RuleContextUnit unitContext,
    required LinterConfig config,
    required String relativePath,
  }) => checkConventions(
    unit: unit,
    lineInfo: unit.lineInfo,
    filePath: relativePath,
    content: unitContext.content,
    config: config.conventions,
  );
}
