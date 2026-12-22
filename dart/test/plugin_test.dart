import 'package:analysis_server_plugin/registry.dart';
// ignore: implementation_imports
import 'package:analysis_server_plugin/src/correction/fix_generators.dart';
import 'package:analyzer/analysis_rule/analysis_rule.dart';
import 'package:analyzer/error/error.dart';
// ignore: implementation_imports
import 'package:analyzer/src/lint/config.dart';
import 'package:dart_linter/dart_linter.dart';
import 'package:test/test.dart';

class _FakeRegistry implements PluginRegistry {
  final List<AbstractAnalysisRule> warningRules = [];

  @override
  Iterable<AbstractAnalysisRule> enabled(Map<String, RuleConfig> ruleConfigs) =>
      warningRules;

  @override
  void registerWarningRule(AbstractAnalysisRule rule) {
    warningRules.add(rule);
  }

  @override
  void registerLintRule(AbstractAnalysisRule rule) {}

  @override
  void registerAssist(ProducerGenerator generator) {}

  @override
  void registerFixForRule(DiagnosticCode code, ProducerGenerator generator) {}
}

void main() {
  test('DartLinterPlugin registers all built-in warning rules', () {
    final plugin = DartLinterPlugin();
    final registry = _FakeRegistry();
    plugin.register(registry);
    expect(registry.warningRules.map((r) => r.name), equals(RuleIds.all));
  });
}
