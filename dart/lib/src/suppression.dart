import 'models.dart';

/// Index of `// ignore:` and `// ignore_for_file:` directives in a source file.
class SuppressionIndex {
  static final RegExp _fileIgnorePattern = RegExp(
    r'//\s*ignore_for_file:\s*([^\r\n]+)',
  );
  static final RegExp _lineIgnorePattern = RegExp(r'//\s*ignore:\s*([^\r\n]+)');

  final Set<String> _fileSuppressed;
  final Map<int, Set<String>> _lineSuppressed;

  /// Creates a [SuppressionIndex] with [_fileSuppressed] and [_lineSuppressed].
  const SuppressionIndex._(this._fileSuppressed, this._lineSuppressed);

  /// Parses all ignore comments from [content].
  factory SuppressionIndex.parse(String content) {
    final fileSuppressed = <String>{};
    final lineSuppressed = <int, Set<String>>{};
    final lines = content.split('\n');

    for (var i = 0; i < lines.length; i++) {
      final line = lines[i];
      final lineNumber = i + 1;

      final fileMatch = _fileIgnorePattern.firstMatch(line);
      if (fileMatch != null) {
        fileSuppressed.addAll(_parseNames(fileMatch.group(1)!));
        continue;
      }

      final lineMatch = _lineIgnorePattern.firstMatch(line);
      if (lineMatch == null) continue;

      final names = _parseNames(lineMatch.group(1)!);
      lineSuppressed.putIfAbsent(lineNumber, () => <String>{}).addAll(names);

      final isStandaloneComment = line.trimLeft().startsWith('//');
      if (isStandaloneComment) {
        lineSuppressed
            .putIfAbsent(lineNumber + 1, () => <String>{})
            .addAll(names);
      }
    }

    return SuppressionIndex._(fileSuppressed, lineSuppressed);
  }

  /// Returns whether [rule] is suppressed on one-based [line].
  bool isSuppressed(String rule, int line) {
    final normalized = normalizeRuleName(rule);
    if (_fileSuppressed.contains('all') ||
        _fileSuppressed.contains(normalized)) {
      return true;
    }
    final onLine = _lineSuppressed[line];
    if (onLine == null) return false;
    return onLine.contains('all') || onLine.contains(normalized);
  }

  /// Splits and normalizes comma-separated rule names from [raw].
  static Iterable<String> _parseNames(String raw) => raw
      .split(',')
      .map((s) => s.trim())
      .where((s) => s.isNotEmpty)
      .map(normalizeRuleName);
}
