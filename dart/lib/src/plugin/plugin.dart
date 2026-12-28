import 'package:analysis_server_plugin/plugin.dart';
import 'package:analysis_server_plugin/registry.dart';

import 'config_cache.dart';
import 'rules.dart';

/// Native Dart Analysis Server plugin exposing all `dart_linter` AST rules.
class DartLinterPlugin extends Plugin {
  final PluginConfigCache _configCache = PluginConfigCache();

  @override
  String get name => 'Shikkanime Dart Linter';

  @override
  void register(PluginRegistry registry) {
    registry.registerWarningRule(CognitiveComplexityAnalysisRule(_configCache));
    registry.registerWarningRule(
      MaxConditionOperandsAnalysisRule(_configCache),
    );
    registry.registerWarningRule(MergeableIfReturnAnalysisRule(_configCache));
    registry.registerWarningRule(ConsecutiveWhereAnalysisRule(_configCache));
    registry.registerWarningRule(WhereNotNullAnalysisRule(_configCache));
    registry.registerWarningRule(ConstantOrderAnalysisRule(_configCache));
    registry.registerWarningRule(DartdocAnalysisRule(_configCache));
    registry.registerWarningRule(
      UnusedPrivateFunctionsAnalysisRule(_configCache),
    );
    registry.registerWarningRule(MaxFileLinesAnalysisRule(_configCache));
    registry.registerWarningRule(SameModuleExtensionAnalysisRule(_configCache));
    registry.registerWarningRule(ConventionsAnalysisRule(_configCache));
  }
}
