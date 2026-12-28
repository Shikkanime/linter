/// Canonical rule identifiers shared by the CLI, config, and analyzer plugin.
abstract final class RuleIds {
  /// Sonar S3776 cognitive complexity limit per function or method.
  static const String cognitiveComplexity = 'cognitive_complexity';

  /// Maximum number of boolean operands inside a single condition.
  static const String maxConditionOperands = 'max_condition_operands';

  /// Consecutive `if (...) return <same>;` guards that can be merged.
  static const String mergeableIfReturn = 'mergeable_if_return';

  /// Consecutive `.where(...).where(...)` calls that can be combined.
  static const String consecutiveWhere = 'consecutive_where';

  /// `.where((x) => x != null)` calls replaceable by `.nonNulls`.
  static const String whereNotNull = 'where_not_null';

  /// Constant declarations placed after non-const members.
  static const String constantOrder = 'constant_order';

  /// Missing or forbidden Dartdoc comments.
  static const String dartdoc = 'dartdoc';

  /// Unreferenced private (or optionally public) functions and methods.
  static const String unusedFunctions = 'unused_functions';

  /// Maximum effective line count per source file.
  static const String maxFileLines = 'max_file_lines';

  /// Extensions targeting types declared in the same module or source set.
  static const String sameModuleExtension = 'same_module_extension';

  /// Project-defined forbidden paths, patterns, and DTO conventions.
  static const String conventions = 'conventions';

  /// Ordered list of every built-in rule identifier.
  static const List<String> all = [
    cognitiveComplexity,
    maxConditionOperands,
    mergeableIfReturn,
    consecutiveWhere,
    whereNotNull,
    constantOrder,
    dartdoc,
    unusedFunctions,
    maxFileLines,
    sameModuleExtension,
    conventions,
  ];
}

/// Normalizes a user-supplied [raw] rule name from CLI, YAML, or `// ignore:`.
String normalizeRuleName(String raw) {
  final normalized = raw.trim().toLowerCase().replaceAll('-', '_');
  if (normalized == 'complexity') return RuleIds.cognitiveComplexity;
  if (normalized == 'file_length') return RuleIds.maxFileLines;
  return normalized;
}

/// Single Sonar S3776 cognitive complexity increment recorded during scoring.
class ComplexityIncrement {
  /// One-based line number where the increment occurred.
  final int line;

  /// Character offset in the source file.
  final int offset;

  /// Character length of the highlighted token.
  final int length;

  /// Short description of the construct (e.g. `if`, `while`, `&&`, `recursion`).
  final String reason;

  /// Nesting penalty applied on top of the base increment of 1.
  final int nesting;

  /// Creates a [ComplexityIncrement] at [line], [offset], and [length] with
  /// [reason] and [nesting] penalty.
  const ComplexityIncrement({
    required this.line,
    required this.offset,
    required this.length,
    required this.reason,
    this.nesting = 0,
  });

  /// Total contribution of this increment (`1 + nesting`).
  int get weight => 1 + nesting;

  /// Serializes this increment to a JSON-compatible map.
  Map<String, Object> toJson() => {
    'line': line,
    'reason': reason,
    'nesting': nesting,
    'weight': weight,
  };
}

/// Single lint violation reported by any rule in the engine.
class LintViolation {
  /// Canonical rule identifier from [RuleIds].
  final String rule;

  /// Relative POSIX path of the file containing the violation.
  final String filePath;

  /// One-based line number.
  final int line;

  /// One-based column number.
  final int column;

  /// Character offset in the source file.
  final int offset;

  /// Character length of the highlighted span.
  final int length;

  /// Human-readable problem description.
  final String message;

  /// Optional short suggestion explaining how to resolve the violation.
  final String? correction;

  /// Optional detailed complexity increments for `--explain`.
  final List<ComplexityIncrement> increments;

  /// Creates a [LintViolation] for [rule] in [filePath] at [line], [column],
  /// [offset], and [length] with [message], optional [correction], and
  /// optional [increments].
  const LintViolation({
    required this.rule,
    required this.filePath,
    required this.line,
    required this.column,
    required this.offset,
    required this.length,
    required this.message,
    this.correction,
    this.increments = const [],
  });

  /// Serializes this violation to a JSON-compatible map, adding complexity
  /// increments when [includeExplain] is `true`.
  Map<String, Object?> toJson({bool includeExplain = false}) {
    final map = <String, Object?>{
      'rule': rule,
      'file': filePath,
      'line': line,
      'column': column,
      'message': message,
    };
    if (correction != null) map['correction'] = correction;
    if (includeExplain && increments.isNotEmpty) {
      map['increments'] = increments.map((i) => i.toJson()).toList();
    }
    return map;
  }
}

/// Aggregated result of linting a set of Dart files.
class LintReport {
  /// Sorted list of all unsuppressed violations.
  final List<LintViolation> violations;

  /// Number of Dart files analyzed after applying exclusions.
  final int filesScanned;

  /// Wall-clock time spent analyzing.
  final Duration elapsed;

  /// Creates a [LintReport] with [violations], [filesScanned], and [elapsed].
  const LintReport({
    required this.violations,
    required this.filesScanned,
    required this.elapsed,
  });

  /// Whether no violations were found.
  bool get isClean => violations.isEmpty;

  /// Number of violations grouped by rule identifier.
  Map<String, int> get countsByRule {
    final counts = <String, int>{};
    for (final v in violations) {
      counts[v.rule] = (counts[v.rule] ?? 0) + 1;
    }
    return counts;
  }
}
