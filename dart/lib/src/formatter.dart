import 'dart:convert';

import 'models.dart';

/// Formats [report] according to [format], optionally including complexity
/// breakdowns when [explain] is `true` and capping files with [maxFiles].
String formatReport(
  LintReport report, {
  String format = 'grouped',
  bool explain = false,
  int? maxFiles,
}) {
  return switch (format.toLowerCase()) {
    'flat' => _formatFlat(report, explain: explain),
    'summary' => _formatSummary(report),
    'json' => _formatJson(report, explain: explain, compact: false),
    'compact-json' => _formatJson(report, explain: explain, compact: true),
    _ => _formatGrouped(report, explain: explain, maxFiles: maxFiles),
  };
}

/// Formats [report] grouped by file with optional [explain] and [maxFiles].
String _formatGrouped(
  LintReport report, {
  required bool explain,
  int? maxFiles,
}) {
  final out = StringBuffer();
  if (report.isClean) {
    out.writeln(
      '0 violations in ${report.filesScanned} file(s) '
      '(${report.elapsed.inMilliseconds} ms).',
    );
    return out.toString();
  }

  final byFile = <String, List<LintViolation>>{};
  for (final v in report.violations) {
    byFile.putIfAbsent(v.filePath, () => []).add(v);
  }

  final entries = byFile.entries.toList();
  final limit = (maxFiles != null && maxFiles > 0) ? maxFiles : entries.length;
  final shown = entries.take(limit);

  for (final entry in shown) {
    out.writeln(entry.key);
    for (final v in entry.value) {
      out.writeln('  ${v.line}:${v.column} [${v.rule}] ${v.message}');
      if (explain && v.increments.isNotEmpty) {
        _writeIncrements(out, v.increments);
      }
    }
    out.writeln();
  }

  if (entries.length > limit) {
    final omitted = entries.length - limit;
    out.writeln('... ($omitted more file(s) omitted; remove --max-files).');
    out.writeln();
  }

  out.write(_formatSummaryLine(report));
  return out.toString();
}

/// Formats [report] as one line per violation with optional [explain].
String _formatFlat(LintReport report, {required bool explain}) {
  final out = StringBuffer();
  for (final v in report.violations) {
    out.writeln('${v.filePath}:${v.line}:${v.column} [${v.rule}] ${v.message}');
    if (explain && v.increments.isNotEmpty) {
      _writeIncrements(out, v.increments);
    }
  }
  out.write(_formatSummaryLine(report));
  return out.toString();
}

/// Formats [report] as totals grouped by rule identifier.
String _formatSummary(LintReport report) {
  final out = StringBuffer();
  out.write(_formatSummaryLine(report));
  if (report.isClean) return out.toString();

  final counts = report.countsByRule.entries.toList()
    ..sort((a, b) => b.value.compareTo(a.value));
  for (final entry in counts) {
    out.writeln('  ${entry.key}: ${entry.value}');
  }
  return out.toString();
}

/// Formats [report] as JSON with optional [explain] and [compact] output.
String _formatJson(
  LintReport report, {
  required bool explain,
  required bool compact,
}) {
  final payload = <String, Object?>{
    'filesScanned': report.filesScanned,
    'elapsedMs': report.elapsed.inMilliseconds,
    'violationCount': report.violations.length,
    'countsByRule': report.countsByRule,
    'violations': report.violations
        .map((v) => v.toJson(includeExplain: explain))
        .toList(),
  };
  final encoder = compact
      ? const JsonEncoder()
      : const JsonEncoder.withIndent('  ');
  return '${encoder.convert(payload)}\n';
}

/// Formats the trailing summary line for [report].
String _formatSummaryLine(LintReport report) =>
    '${report.violations.length} violation(s) in '
    '${report.filesScanned} file(s) '
    '(${report.elapsed.inMilliseconds} ms).\n';

/// Appends a single-line breakdown of [increments] to [out].
void _writeIncrements(StringBuffer out, List<ComplexityIncrement> increments) {
  final parts = increments.map((inc) {
    final nest = inc.nesting > 0 ? ' nest=${inc.nesting}' : '';
    return 'L${inc.line}:${inc.reason}(+${inc.weight}$nest)';
  });
  out.writeln('    breakdown: ${parts.join(' ')}');
}
