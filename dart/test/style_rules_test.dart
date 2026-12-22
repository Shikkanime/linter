import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

void main() {
  test('max_condition_operands flags conditions over limit', () {
    final parsed = parseString(
      content: '''
void f(bool a, bool b, bool c, bool d) {
  if (a && b && c) {}
  if (a && b && c && d) {}
}
''',
      throwIfDiagnostics: false,
    );
    final violations = checkMaxConditionOperands(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/a.dart',
      config: const MaxConditionOperandsConfig(maxOperands: 3),
    );
    expect(violations, hasLength(1));
    expect(violations.single.line, 3);
  });

  test('mergeable_if_return flags consecutive identical simple guards', () {
    final parsed = parseString(
      content: '''
int? f(int a, int b) {
  if (a < 0) return null;
  if (b < 0) return null;
  return a + b;
}
''',
      throwIfDiagnostics: false,
    );
    final violations = checkMergeableIfReturn(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/a.dart',
      config: LinterConfig.defaults(),
    );
    expect(violations, hasLength(1));
    expect(violations.single.line, 3);
  });

  test('consecutive_where and where_not_null detect anti-patterns', () {
    final parsed = parseString(
      content: '''
List<int> f(List<int?> items) {
  return items
      .where((x) => x != null)
      .where((x) => x! > 0)
      .cast<int>()
      .toList();
}
''',
      throwIfDiagnostics: false,
    );
    final consec = checkConsecutiveWhere(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/a.dart',
    );
    final notNull = checkWhereNotNull(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      filePath: 'lib/a.dart',
    );
    expect(consec, hasLength(1));
    expect(notNull, hasLength(1));
  });
}
