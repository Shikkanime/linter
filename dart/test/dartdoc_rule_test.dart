import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  List<LintViolation> lint(
    String content, {
    String path = 'lib/a.dart',
    DartdocConfig config = const DartdocConfig(),
  }) {
    final parsed = parseString(content: content, throwIfDiagnostics: false);
    return checkDartdoc(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: path,
      config: config,
    );
  }

  test(
    'flags undocumented public types, fields, methods, and private helpers',
    () {
      final violations = lint('''
void main() {}

/// Documented helper returning [value].
void good(int value) {}

void bad() {}

class UndocClass {}

/// Sample class.
class A {
  /// Creates A.
  A();

  int missingField = 0;

  @override
  String toString() => 'A';

  /// Current count.
  int get count => 0;
  set count(int value) {}

  void missing() {}
  void _priv() {}
}

class _PrivateHelper {
  _PrivateHelper();
  int internalField = 1;
}
''');
      final messages = violations.map((v) => v.message).toList();
      expect(messages, anyElement(contains('function "bad"')));
      expect(messages, anyElement(contains('class "UndocClass"')));
      expect(messages, anyElement(contains('field "missingField"')));
      expect(messages, anyElement(contains('method "missing"')));
      expect(messages, anyElement(contains('method "_priv"')));
      expect(messages, isNot(anyElement(contains('setter "count"'))));
      expect(messages, isNot(anyElement(contains('internalField'))));
      expect(messages, isNot(anyElement(contains('constructor'))));
    },
  );

  test('validates [param] references and ignores wildcard parameters', () {
    final violations = lint('''
/// Adds [a] without documenting the second argument.
int add(int a, int b) => a + b;

/// Computes value from [user.name] and ignores wildcard.
String format(Object user, int _) => user.toString();
''');
    expect(violations, hasLength(1));
    expect(violations.single.message, contains('[b]'));
    expect(violations.single.message, isNot(contains('[a]')));
  });

  test('forbids block doc comments and Javadoc tags outside code spans', () {
    final violations = lint('''
/** Block doc comment. */
void blockFn() {}

/// Documents an example.
/// @param x should not be used.
void tagFn(int x) {}

/// Mentions `@param` in backticks and [x].
///
/// ```dart
/// /// @return ignored inside fence
/// ```
void cleanFn(int x) {}
''');
    final messages = violations.map((v) => v.message).toList();
    expect(messages, anyElement(contains('/** ... */')));
    expect(messages, anyElement(contains('@param')));
    expect(messages, isNot(anyElement(contains('cleanFn'))));
  });

  test('skips private declarations when includePrivate is false', () {
    final violations = lint(
      'void _helper() {}',
      config: const DartdocConfig(includePrivate: false),
    );
    expect(violations, isEmpty);
  });

  test('skips test files by default', () {
    final violations = lint('void helper() {}', path: 'test/a_test.dart');
    expect(violations, isEmpty);
  });
}
