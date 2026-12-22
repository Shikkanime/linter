import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  List<LintViolation> run(
    String source, {
    String path = 'lib/sample.dart',
    int maxComplexity = 0,
    bool splitTestCallbacks = true,
  }) {
    final parsed = parseString(content: source, throwIfDiagnostics: false);
    return checkCognitiveComplexity(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: path,
      config: ComplexityConfig(
        maxComplexity: maxComplexity,
        splitTestCallbacks: splitTestCallbacks,
      ),
    );
  }

  test('scores nested if/else/loops and boolean chains per S3776', () {
    final violations = run('''
int f(int a, int b, int c, int d) {
  if (a > 0 && b > 0 || c > 0) {
    for (var i = 0; i < d; i++) {
      if (i % 2 == 0) {
        return i;
      } else if (i == 3) {
        continue;
      } else {
        return -1;
      }
    }
  }
  return 0;
}
''');
    expect(violations, hasLength(1));
    // if(+1), &&(+1), ||(+1), for(+2), inner if(+3), else if(+1), else(+1) = 10
    expect(violations.single.message, contains('is 10'));
    expect(violations.single.increments, isNotEmpty);
  });

  test('scores switch once regardless of number of cases', () {
    final violations = run('''
int f(int x) => switch (x) {
  1 => 10,
  2 => 20,
  3 => 30,
  _ => 0,
};
''');
    expect(violations, hasLength(1));
    expect(violations.single.message, contains('is 1'));
  });

  test('scores direct self-recursion as +1', () {
    final violations = run('''
int fib(int n) {
  return fib(n - 1) + fib(n - 2);
}
''');
    expect(violations, hasLength(1));
    expect(violations.single.message, contains('is 2'));
  });

  test('handles class and enum namePart.typeName in analyzer 14', () {
    final violations = run('''
class Box {
  int check(bool a) => a ? 1 : 0;
}
enum Kind {
  a;
  int code(bool b) => b ? 1 : 0;
}
''');
    expect(violations, hasLength(2));
    expect(violations[0].message, contains('Box.check'));
    expect(violations[1].message, contains('Kind.code'));
  });

  test('splits group/test callbacks in test files', () {
    const source = '''
void main() {
  group('g', () {
    test('t', () {
      for (var i = 0; i < 3; i++) {
        if (i == 1) {}
      }
    });
  });
}
''';
    final split = run(
      source,
      path: 'test/sample_test.dart',
      maxComplexity: 2,
      splitTestCallbacks: true,
    );
    expect(split, hasLength(1));
    expect(split.single.message, contains('test callback'));
    expect(split.single.message, contains('is 3'));

    final unsplit = run(
      source,
      path: 'test/sample_test.dart',
      maxComplexity: 2,
      splitTestCallbacks: false,
    );
    expect(unsplit, hasLength(1));
    expect(unsplit.single.message, contains('"main"'));
  });
}
