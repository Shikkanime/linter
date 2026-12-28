import 'dart:io';

import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/source/line_info.dart';
import 'package:path/path.dart' as p;

import 'config.dart';
import 'models.dart';
import 'rules/complexity_rule.dart';
import 'rules/constant_order_rule.dart';
import 'rules/conventions_rule.dart';
import 'rules/dartdoc_rule.dart';
import 'rules/file_length_rule.dart';
import 'rules/same_module_extension_rule.dart';
import 'rules/style_rules.dart';
import 'rules/unused_functions_rule.dart';
import 'suppression.dart';

/// Orchestrates single-pass AST analysis across a set of Dart files.
class LinterEngine {
  /// Runs rules configured in [config] over [files] relative to [rootDir],
  /// optionally restricted to [onlyRules].
  static LintReport analyzeFiles(
    List<File> files, {
    required String rootDir,
    required LinterConfig config,
    Set<String>? onlyRules,
  }) {
    final stopwatch = Stopwatch()..start();
    final violations = <LintViolation>[];
    final usageData = <FileUsageData>[];
    final extensionData = <FileExtensionData>[];
    final suppressions = <String, SuppressionIndex>{};
    var scanned = 0;

    final checkUnused =
        _isRuleEnabled(onlyRules, RuleIds.unusedFunctions) &&
        config.unusedFunctions.enabled;
    final checkExtensions =
        _isRuleEnabled(onlyRules, RuleIds.sameModuleExtension) &&
        config.sameModuleExtension.enabled;

    for (final file in files) {
      final relPath = normalizeRelativePath(
        p.relative(file.path, from: rootDir),
      );
      if (config.isExcluded(relPath)) continue;
      scanned++;

      final result = _analyzeSingleFile(
        file: file,
        relPath: relPath,
        config: config,
        onlyRules: onlyRules,
        collectUsages: checkUnused,
        collectExtensions: checkExtensions,
      );
      suppressions[relPath] = result.suppression;
      violations.addAll(result.violations);
      if (result.usage != null) usageData.add(result.usage!);
      if (result.extensionData != null) {
        extensionData.add(result.extensionData!);
      }
    }

    if (checkUnused) {
      final unused = evaluateUnusedFunctions(
        files: usageData,
        config: config.unusedFunctions,
      );
      violations.addAll(_filterSuppressedByFile(unused, suppressions));
    }

    if (checkExtensions) {
      final extViolations = evaluateSameModuleExtensions(
        files: extensionData,
        config: config.sameModuleExtension,
      );
      violations.addAll(_filterSuppressedByFile(extViolations, suppressions));
    }

    violations.sort(_compareViolations);
    stopwatch.stop();
    return LintReport(
      violations: violations,
      filesScanned: scanned,
      elapsed: stopwatch.elapsed,
    );
  }

  /// Returns whether [ruleId] is active given the [onlyRules] filter.
  static bool _isRuleEnabled(Set<String>? onlyRules, String ruleId) =>
      onlyRules == null || onlyRules.contains(ruleId);

  /// Parses and runs single-file rules on [file] at [relPath] using [config],
  /// [onlyRules], optional [collectUsages], and optional [collectExtensions].
  static ({
    List<LintViolation> violations,
    SuppressionIndex suppression,
    FileUsageData? usage,
    FileExtensionData? extensionData,
  })
  _analyzeSingleFile({
    required File file,
    required String relPath,
    required LinterConfig config,
    required Set<String>? onlyRules,
    required bool collectUsages,
    required bool collectExtensions,
  }) {
    final content = file.readAsStringSync();
    final suppression = SuppressionIndex.parse(content);
    final parsed = parseString(
      content: content,
      path: file.path,
      throwIfDiagnostics: false,
    );
    final raw = _collectFileViolations(
      unit: parsed.unit,
      lineInfo: parsed.lineInfo,
      relPath: relPath,
      content: content,
      config: config,
      onlyRules: onlyRules,
    );
    final filtered = raw
        .where((v) => !suppression.isSuppressed(v.rule, v.line))
        .toList();
    final usage = collectUsages
        ? collectDeclarationsAndUsages(
            unit: parsed.unit,
            lineInfo: parsed.lineInfo,
            filePath: relPath,
          )
        : null;
    final extData = collectExtensions
        ? collectExtensionData(
            unit: parsed.unit,
            lineInfo: parsed.lineInfo,
            filePath: relPath,
          )
        : null;
    return (
      violations: filtered,
      suppression: suppression,
      usage: usage,
      extensionData: extData,
    );
  }

  /// Collects per-file violations for [unit] and [content] at [relPath] using
  /// [lineInfo], [config], and [onlyRules].
  static List<LintViolation> _collectFileViolations({
    required CompilationUnit unit,
    required LineInfo lineInfo,
    required String relPath,
    required String content,
    required LinterConfig config,
    required Set<String>? onlyRules,
  }) {
    final out = <LintViolation>[];
    void addIf(String id, bool active, List<LintViolation> Function() run) {
      if (active && _isRuleEnabled(onlyRules, id)) out.addAll(run());
    }

    addIf(
      RuleIds.cognitiveComplexity,
      config.complexity.enabled,
      () => checkCognitiveComplexity(
        unit: unit,
        lineInfo: lineInfo,
        filePath: relPath,
        config: config.complexity,
      ),
    );
    addIf(
      RuleIds.maxConditionOperands,
      config.maxConditionOperands.enabled,
      () => checkMaxConditionOperands(
        unit: unit,
        lineInfo: lineInfo,
        filePath: relPath,
        config: config.maxConditionOperands,
      ),
    );
    addIf(
      RuleIds.mergeableIfReturn,
      config.mergeableIfReturn.enabled,
      () => checkMergeableIfReturn(
        unit: unit,
        lineInfo: lineInfo,
        filePath: relPath,
        config: config,
      ),
    );
    addIf(
      RuleIds.consecutiveWhere,
      config.consecutiveWhere.enabled,
      () => checkConsecutiveWhere(
        unit: unit,
        lineInfo: lineInfo,
        filePath: relPath,
      ),
    );
    addIf(
      RuleIds.whereNotNull,
      config.whereNotNull.enabled,
      () =>
          checkWhereNotNull(unit: unit, lineInfo: lineInfo, filePath: relPath),
    );
    addIf(
      RuleIds.constantOrder,
      config.constantOrder.enabled,
      () =>
          checkConstantOrder(unit: unit, lineInfo: lineInfo, filePath: relPath),
    );
    addIf(
      RuleIds.dartdoc,
      config.dartdoc.enabled,
      () => checkDartdoc(
        unit: unit,
        lineInfo: lineInfo,
        filePath: relPath,
        config: config.dartdoc,
      ),
    );
    addIf(
      RuleIds.maxFileLines,
      config.maxFileLines.enabled,
      () => checkMaxFileLines(
        content: content,
        filePath: relPath,
        config: config.maxFileLines,
      ),
    );
    addIf(
      RuleIds.conventions,
      config.conventions.enabled,
      () => checkConventions(
        unit: unit,
        lineInfo: lineInfo,
        filePath: relPath,
        content: content,
        config: config.conventions,
      ),
    );
    return out;
  }

  /// Drops [violations] suppressed by their file entry in [suppressions].
  static Iterable<LintViolation> _filterSuppressedByFile(
    List<LintViolation> violations,
    Map<String, SuppressionIndex> suppressions,
  ) => violations.where((v) {
    final sup = suppressions[v.filePath];
    return sup == null || !sup.isSuppressed(v.rule, v.line);
  });

  /// Collects all `.dart` files under [paths] relative to [rootDir].
  static List<File> collectDartFiles(String rootDir, List<String> paths) {
    final targets = paths.isEmpty ? [rootDir] : paths;
    final seen = <String>{};
    final result = <File>[];

    for (final rawTarget in targets) {
      final resolved = p.isAbsolute(rawTarget)
          ? rawTarget
          : p.join(rootDir, rawTarget);
      if (FileSystemEntity.isFileSync(resolved)) {
        _addIfDart(File(p.normalize(resolved)), seen, result);
        continue;
      }
      if (!FileSystemEntity.isDirectorySync(resolved)) continue;
      for (final entity in Directory(resolved).listSync(recursive: true)) {
        if (entity is File) {
          _addIfDart(entity, seen, result);
        }
      }
    }

    result.sort((a, b) => a.path.compareTo(b.path));
    return result;
  }

  /// Adds [file] to [out] when it is a unique `.dart` path not yet in [seen].
  static void _addIfDart(File file, Set<String> seen, List<File> out) {
    if (!file.path.endsWith('.dart')) return;
    if (seen.add(p.normalize(p.absolute(file.path)))) {
      out.add(file);
    }
  }

  /// Orders [a] and [b] by file path, line number, and column number.
  static int _compareViolations(LintViolation a, LintViolation b) {
    final fileCmp = a.filePath.compareTo(b.filePath);
    if (fileCmp != 0) return fileCmp;
    final lineCmp = a.line.compareTo(b.line);
    if (lineCmp != 0) return lineCmp;
    return a.column.compareTo(b.column);
  }
}
