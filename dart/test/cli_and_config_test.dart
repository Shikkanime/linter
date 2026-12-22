import 'dart:io';

import 'package:dart_linter/dart_linter.dart';
import 'package:path/path.dart' as p;
import 'package:test/test.dart';

void main() {
  test('SuppressionIndex supports ignore and ignore_for_file', () {
    final index = SuppressionIndex.parse('''
// ignore_for_file: dartdoc
// ignore: cognitive_complexity
int f() => 1;
int g() => 2; // ignore: unused-functions
''');
    expect(index.isSuppressed(RuleIds.dartdoc, 99), isTrue);
    expect(index.isSuppressed(RuleIds.cognitiveComplexity, 3), isTrue);
    expect(index.isSuppressed(RuleIds.unusedFunctions, 4), isTrue);
    expect(index.isSuppressed(RuleIds.constantOrder, 4), isFalse);
  });

  test(
    'CLI respects dart_linter.yaml exclusions and returns exit codes',
    () async {
      final tmp = Directory.systemTemp.createTempSync('dart_linter_cli_');
      addTearDown(() => tmp.deleteSync(recursive: true));

      File(p.join(tmp.path, 'dart_linter.yaml')).writeAsStringSync('''
exclude:
  - "**/*.g.dart"
complexity:
  max_complexity: 1
''');
      Directory(p.join(tmp.path, 'lib')).createSync();
      File(p.join(tmp.path, 'lib', 'gen.g.dart')).writeAsStringSync('''
int x(bool a, bool b) => a && b ? 1 : 0;
''');
      File(p.join(tmp.path, 'lib', 'app.dart')).writeAsStringSync('''
/// Simple helper.
int ok() => 1;
''');

      final out = StringBuffer();
      final err = StringBuffer();
      final code = await runCli(
        ['--format=summary'],
        workingDirectory: tmp.path,
        out: out,
        err: err,
      );
      expect(code, 0);
      expect(err.toString(), isEmpty);
      expect(out.toString(), contains('0 violation(s) in 1 file(s)'));
    },
  );
}
