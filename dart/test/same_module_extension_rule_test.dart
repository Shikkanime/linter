import 'dart:io';

import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:path/path.dart' as p;
import 'package:test/test.dart';

void main() {
  test(
    'flags same-file and same-module extensions while allowing exempt cases',
    () {
      final tempDir = Directory.systemTemp.createTempSync('dart_linter_ext_');
      addTearDown(() => tempDir.deleteSync(recursive: true));

      File writeFile(String rel, String content) {
        final file = File(p.join(tempDir.path, rel));
        file.parent.createSync(recursive: true);
        file.writeAsStringSync(content);
        return file;
      }

      final files = [
        writeFile('packages/models/lib/user.dart', '''
class User {
  final String name;
  const User(this.name);
}

class Box<T> {
  final T value;
  const Box(this.value);
}

extension SameFileUserExt on User {
  String get label => name;
}

extension NullableUserExt on User? {
  String get safeName => this?.name ?? '';
}

extension UnspecializedBoxExt<T> on Box<T> {
  T unwrap() => value;
}

extension SpecializedStringBoxExt on Box<String> {
  String trimmed() => value.trim();
}

extension BoundedBoxExt<T extends Comparable<T>> on Box<T> {
  int compareValue(T other) => value.compareTo(other);
}

extension ExternalStringExt on String {
  String exclaim() => '\$this!';
}

// ignore: same_module_extension
extension SuppressedUserExt on User {
  String get upper => name.toUpperCase();
}
'''),
        writeFile('packages/models/lib/user_helpers.dart', '''
import 'package:external_pkg/user.dart' as ext;
import 'user.dart';

extension CrossFileSameModuleExt on User {
  String get lower => name.toLowerCase();
}

extension ExternalAliasExt on ext.User {
  String get remote => toString();
}
'''),
        writeFile('packages/api/lib/user_dto.dart', '''
import 'package:models/user.dart';

extension CrossModuleUserDto on User {
  String toDto() => name;
}
'''),
        writeFile('packages/models/test/user_test_ext.dart', '''
import 'package:models/user.dart';

extension TestUserExt on User {
  String debugLabel() => name;
}
'''),
      ];

      final report = LinterEngine.analyzeFiles(
        files,
        rootDir: tempDir.path,
        config: LinterConfig.defaults(),
        onlyRules: {RuleIds.sameModuleExtension},
      );

      expect(
        report.violations.map((v) => '${v.filePath}:${v.line}').toList(),
        equals([
          'packages/models/lib/user.dart:11',
          'packages/models/lib/user.dart:19',
          'packages/models/lib/user_helpers.dart:4',
        ]),
      );

      final disabled = LinterEngine.analyzeFiles(
        files,
        rootDir: tempDir.path,
        config: LinterConfig(
          sameModuleExtension: const SimpleRuleConfig(enabled: false),
        ),
        onlyRules: {RuleIds.sameModuleExtension},
      );
      expect(disabled.violations, isEmpty);
    },
  );

  test(
    'checkSameModuleExtensionsInUnit resolves same-module relative imports',
    () {
      final tempDir = Directory.systemTemp.createTempSync(
        'dart_linter_unit_ext_',
      );
      addTearDown(() => tempDir.deleteSync(recursive: true));

      final modelFile = File(p.join(tempDir.path, 'lib/model.dart'))
        ..parent.createSync(recursive: true)
        ..writeAsStringSync('class Model {}\n');
      final extFile = File(p.join(tempDir.path, 'lib/ext.dart'))
        ..writeAsStringSync(
          "import 'model.dart';\nextension ModelExt on Model {}\n",
        );
      expect(modelFile.existsSync(), isTrue);

      final parsed = parseString(
        content: extFile.readAsStringSync(),
        path: extFile.path,
        throwIfDiagnostics: false,
      );
      final violations = checkSameModuleExtensionsInUnit(
        unit: parsed.unit,
        lineInfo: parsed.lineInfo,
        filePath: 'lib/ext.dart',
        absoluteFilePath: extFile.path,
        config: const SimpleRuleConfig(),
      );
      expect(violations, hasLength(1));
      expect(violations.single.line, 2);
    },
  );
}
