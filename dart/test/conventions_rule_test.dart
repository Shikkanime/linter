import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  test('reports forbidden patterns, path segments, and extra DTO class', () {
    const content = '''
// print("ignored in comment")
void run() {
  print("oops");
}

class FirstDto {}
class SecondDto {}
''';
    final parsed = parseString(content: content, throwIfDiagnostics: false);
    final violations = checkConventions(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/legacy/dto/sample.dart',
      content: content,
      config: const ConventionsConfig(
        forbiddenPathSegments: ['/legacy/'],
        oneDtoClassPerFile: true,
        dtoPaths: ['**/dto/*.dart'],
        forbiddenPatterns: [
          ForbiddenPattern(
            id: 'no-print',
            pattern: 'print(',
            message: 'Use a logger.',
          ),
        ],
      ),
    );
    expect(violations, hasLength(3));
    expect(violations.map((v) => v.message).join('\n'), contains('legacy'));
    expect(violations.map((v) => v.message).join('\n'), contains('no-print'));
    expect(violations.map((v) => v.message).join('\n'), contains('SecondDto'));
  });
}
