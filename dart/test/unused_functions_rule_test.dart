import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  test('detects dead private self-recursive function', () {
    final parsed = parseString(
      content: '''
int _dead(int n) => n <= 0 ? 0 : _dead(n - 1);
int _used() => 42;
void main() {
  _used();
}
''',
      throwIfDiagnostics: false,
    );
    final data = collectDeclarationsAndUsages(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/a.dart',
    );
    final violations = evaluateUnusedFunctions(
      files: [data],
      config: const UnusedFunctionsConfig(),
    );
    expect(violations, hasLength(1));
    expect(violations.single.message, contains('_dead'));
  });

  test('tracks cross-file references when checkPublic is true', () {
    final p1 = parseString(
      content: 'void usedPub() {}\nvoid deadPub() {}',
      throwIfDiagnostics: false,
    );
    final p2 = parseString(
      content: 'void main() { usedPub(); }',
      throwIfDiagnostics: false,
    );
    final violations = evaluateUnusedFunctions(
      files: [
        collectDeclarationsAndUsages(
          unit: p1.unit,
          lineInfo: p1.lineInfo,
          filePath: 'lib/a.dart',
        ),
        collectDeclarationsAndUsages(
          unit: p2.unit,
          lineInfo: p2.lineInfo,
          filePath: 'lib/b.dart',
        ),
      ],
      config: const UnusedFunctionsConfig(checkPublic: true),
    );
    expect(violations, hasLength(1));
    expect(violations.single.message, contains('deadPub'));
  });
}
