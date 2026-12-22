import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  test('flags static const after non-const member and top-level const', () {
    final parsed = parseString(
      content: '''
final x = 1;
const badTop = 2;

class Sample {
  static const goodConst = 1;
  final int value = 2;
  static const badConst = 3;
}
''',
      throwIfDiagnostics: false,
    );
    final violations = checkConstantOrder(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/a.dart',
    );
    expect(violations, hasLength(2));
    expect(violations[0].message, contains('badTop'));
    expect(violations[1].message, contains('badConst'));
  });
}
