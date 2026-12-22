import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/source/line_info.dart';

import '../config.dart';
import '../models.dart';

/// Reports project convention violations in [unit] and [content] at
/// [filePath], using [lineInfo] and [config].
List<LintViolation> checkConventions({
  required CompilationUnit unit,
  required LineInfo lineInfo,
  required String filePath,
  required String content,
  required ConventionsConfig config,
}) {
  if (!config.enabled) return const [];
  final normPath = normalizeRelativePath(filePath);
  final violations = <LintViolation>[];

  _checkForbiddenSegments(normPath, config, violations);
  _checkForbiddenPatterns(normPath, content, lineInfo, config, violations);
  _checkOneDtoPerFile(unit, normPath, lineInfo, config, violations);

  return violations;
}

/// Appends violations to [violations] if [normPath] matches segments in
/// [config].
void _checkForbiddenSegments(
  String normPath,
  ConventionsConfig config,
  List<LintViolation> violations,
) {
  for (final segment in config.forbiddenPathSegments) {
    if (!normPath.contains(segment)) continue;
    violations.add(
      LintViolation(
        rule: RuleIds.conventions,
        filePath: normPath,
        line: 1,
        column: 1,
        offset: 0,
        length: 1,
        message: 'Path contains forbidden segment "$segment".',
      ),
    );
  }
}

/// Scans [content] at [normPath] for patterns in [config], appending matches
/// to [violations] with positions from [lineInfo].
void _checkForbiddenPatterns(
  String normPath,
  String content,
  LineInfo lineInfo,
  ConventionsConfig config,
  List<LintViolation> violations,
) {
  if (config.forbiddenPatterns.isEmpty) return;
  final lines = content.split('\n');
  for (final rule in config.forbiddenPatterns) {
    if (rule.paths.isNotEmpty && !matchesAnyGlob(normPath, rule.paths)) {
      continue;
    }
    _scanPatternInLines(normPath, lines, lineInfo, rule, violations);
  }
}

/// Checks each line in [lines] at [normPath] against [rule] using [lineInfo]
/// and appends matches to [violations].
void _scanPatternInLines(
  String normPath,
  List<String> lines,
  LineInfo lineInfo,
  ForbiddenPattern rule,
  List<LintViolation> violations,
) {
  for (var i = 0; i < lines.length; i++) {
    final line = lines[i];
    final trimmed = line.trimLeft();
    final isComment = trimmed.startsWith('//') || trimmed.startsWith('*');
    if (rule.regex == null && isComment) continue;

    final match = _findPatternMatch(line, rule);
    if (match == null) continue;
    final offset = lineInfo.getOffsetOfLine(i) + match.start;
    violations.add(
      LintViolation(
        rule: RuleIds.conventions,
        filePath: normPath,
        line: i + 1,
        column: match.start + 1,
        offset: offset,
        length: match.length,
        message: '[${rule.id}] ${rule.message}',
      ),
    );
  }
}

/// Finds the first match of [rule] in [line], returning its span or `null`.
({int start, int length})? _findPatternMatch(
  String line,
  ForbiddenPattern rule,
) {
  final regex = rule.regex;
  if (regex != null) {
    final m = regex.firstMatch(line);
    if (m == null) return null;
    return (start: m.start, length: m.end - m.start);
  }
  final literal = rule.pattern;
  if (literal == null || literal.isEmpty) return null;
  final idx = line.indexOf(literal);
  if (idx < 0) return null;
  return (start: idx, length: literal.length);
}

/// Ensures [unit] at [normPath] declares at most one public DTO class per
/// [config], recording extras in [violations] with [lineInfo].
void _checkOneDtoPerFile(
  CompilationUnit unit,
  String normPath,
  LineInfo lineInfo,
  ConventionsConfig config,
  List<LintViolation> violations,
) {
  if (!config.oneDtoClassPerFile ||
      config.dtoPaths.isEmpty ||
      !matchesAnyGlob(normPath, config.dtoPaths)) {
    return;
  }

  var publicClassCount = 0;
  for (final decl in unit.declarations) {
    if (decl is! ClassDeclaration) continue;
    final token = decl.namePart.typeName;
    if (token.lexeme.startsWith('_')) continue;
    publicClassCount++;
    if (publicClassCount <= 1) continue;
    final loc = lineInfo.getLocation(token.offset);
    violations.add(
      LintViolation(
        rule: RuleIds.conventions,
        filePath: normPath,
        line: loc.lineNumber,
        column: loc.columnNumber,
        offset: token.offset,
        length: token.length,
        message:
            'DTO file should declare at most one public class '
            '(extra class "${token.lexeme}").',
      ),
    );
  }
}
