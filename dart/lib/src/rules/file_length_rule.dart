import '../config.dart';
import '../models.dart';

/// Reports files whose line count exceeds the limit configured in [config].
///
/// Counts lines in [content] for [filePath], honoring comment, blank-line,
/// test-file, and glob exclusions in [config].
List<LintViolation> checkMaxFileLines({
  required String content,
  required String filePath,
  required MaxFileLinesConfig config,
}) {
  if (!config.enabled || config.maxLines <= 0) return const [];
  final skipByPath =
      (config.excludeTestFiles && isTestPath(filePath)) ||
      matchesAnyGlob(filePath, config.excludedPaths);
  if (skipByPath) return const [];

  final count = _countLines(content, config);
  if (count <= config.maxLines) return const [];

  final unitLabel = config.ignoreComments ? 'code lines' : 'lines';
  return [
    LintViolation(
      rule: RuleIds.maxFileLines,
      filePath: filePath,
      line: 1,
      column: 1,
      offset: 0,
      length: 1,
      message: 'File has $count $unitLabel (max ${config.maxLines}).',
      correction: 'Split cohesive responsibilities into smaller files.',
    ),
  ];
}

/// Counts effective lines in [content] according to [config].
int _countLines(String content, MaxFileLinesConfig config) {
  final rawLines = content.split('\n');
  final end = rawLines.isNotEmpty && rawLines.last.isEmpty
      ? rawLines.length - 1
      : rawLines.length;

  var count = 0;
  var inBlockComment = false;
  for (var i = 0; i < end; i++) {
    final result = _classifyLine(rawLines[i], inBlockComment, config);
    inBlockComment = result.inBlockComment;
    if (result.counted) count++;
  }
  return count;
}

/// Evaluates whether [line] counts under [config] given [inBlockComment].
({bool counted, bool inBlockComment}) _classifyLine(
  String line,
  bool inBlockComment,
  MaxFileLinesConfig config,
) {
  final trimmed = line.trim();
  if (config.ignoreBlankLines && trimmed.isEmpty) {
    return (counted: false, inBlockComment: inBlockComment);
  }
  if (!config.ignoreComments) {
    return (counted: true, inBlockComment: false);
  }
  final scan = _stripCommentsOnLine(trimmed, inBlockComment);
  final hasCode = scan.remaining.trim().isNotEmpty;
  return (counted: hasCode, inBlockComment: scan.inBlockComment);
}

/// Strips `//` and `/* ... */` comment segments from trimmed [line], updating
/// [inBlockComment].
({String remaining, bool inBlockComment}) _stripCommentsOnLine(
  String line,
  bool inBlockComment,
) {
  final out = StringBuffer();
  var i = 0;
  var inBlock = inBlockComment;
  while (i < line.length) {
    if (inBlock) {
      final close = line.indexOf('*/', i);
      if (close < 0) return (remaining: out.toString(), inBlockComment: true);
      inBlock = false;
      i = close + 2;
      continue;
    }
    final next = _nextCommentToken(line, i);
    if (next == null) {
      out.write(line.substring(i));
      break;
    }
    out.write(line.substring(i, next.index));
    if (next.isLineComment) break;
    inBlock = true;
    i = next.index + 2;
  }
  return (remaining: out.toString(), inBlockComment: inBlock);
}

/// Finds the earliest `//` or `/*` comment marker in [line] starting at
/// [start], or `null` if none exists.
({int index, bool isLineComment})? _nextCommentToken(String line, int start) {
  final lineIdx = line.indexOf('//', start);
  final blockIdx = line.indexOf('/*', start);
  if (lineIdx < 0 && blockIdx < 0) return null;
  if (blockIdx < 0 || (lineIdx >= 0 && lineIdx < blockIdx)) {
    return (index: lineIdx, isLineComment: true);
  }
  return (index: blockIdx, isLineComment: false);
}
