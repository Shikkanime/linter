import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  test('counts only code lines by default (skips blanks and comments)', () {
    const content = '''
// single line comment
/// doc comment

/* multi-line
   block comment */
final a = 1; // trailing comment counts
final b = 2;
/* inline */ final c = 3;
final d = 4;
''';
    final overLimit = checkMaxFileLines(
      content: content,
      filePath: 'lib/sample.dart',
      config: const MaxFileLinesConfig(maxLines: 3),
    );
    expect(overLimit, hasLength(1));
    expect(overLimit.single.message, contains('4 code lines (max 3)'));

    final exactLimit = checkMaxFileLines(
      content: content,
      filePath: 'lib/sample.dart',
      config: const MaxFileLinesConfig(maxLines: 4),
    );
    expect(exactLimit, isEmpty);
  });

  test(
    'counts raw lines when ignoreComments and ignoreBlankLines are false',
    () {
      const content = '// comment\n\nfinal a = 1;\n';
      final violations = checkMaxFileLines(
        content: content,
        filePath: 'lib/sample.dart',
        config: const MaxFileLinesConfig(
          maxLines: 2,
          ignoreComments: false,
          ignoreBlankLines: false,
        ),
      );
      expect(violations, hasLength(1));
      expect(violations.single.message, contains('3 lines (max 2)'));
    },
  );

  test('excludes test files and excludedPaths', () {
    const content = 'final a = 1;\nfinal b = 2;\n';
    expect(
      checkMaxFileLines(
        content: content,
        filePath: 'test/sample_test.dart',
        config: const MaxFileLinesConfig(maxLines: 1),
      ),
      isEmpty,
    );
    expect(
      checkMaxFileLines(
        content: content,
        filePath: 'test/sample_test.dart',
        config: const MaxFileLinesConfig(maxLines: 1, excludeTestFiles: false),
      ),
      hasLength(1),
    );
    expect(
      checkMaxFileLines(
        content: content,
        filePath: 'lib/generated/big.dart',
        config: const MaxFileLinesConfig(
          maxLines: 1,
          excludedPaths: ['lib/generated/**'],
        ),
      ),
      isEmpty,
    );
  });
}
