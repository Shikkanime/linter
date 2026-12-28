import 'dart:io';

import 'package:path/path.dart' as p;
import 'package:yaml/yaml.dart';

/// Default glob patterns excluded from linting when not overridden.
const List<String> defaultExcludeGlobs = [
  '**/*.g.dart',
  '**/*.freezed.dart',
  '**/*.proto.dart',
  '**/*.mocks.dart',
  '**/.dart_tool/**',
  '**/build/**',
];

/// Configuration for the cognitive complexity rule.
class ComplexityConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Maximum allowed Sonar S3776 score per function or method.
  final int maxComplexity;

  /// Whether `group()`/`test()`/`setUp()` callbacks in tests reset nesting.
  final bool splitTestCallbacks;

  /// Creates a [ComplexityConfig] with [enabled], [maxComplexity], and
  /// [splitTestCallbacks].
  const ComplexityConfig({
    this.enabled = true,
    this.maxComplexity = 15,
    this.splitTestCallbacks = true,
  });

  /// Parses a [ComplexityConfig] from a YAML [map].
  factory ComplexityConfig.fromYaml(YamlMap? map) {
    if (map == null) return const ComplexityConfig();
    return ComplexityConfig(
      enabled: _readBool(map, 'enabled', true),
      maxComplexity: _readInt(map, 'max_complexity', 15),
      splitTestCallbacks: _readBool(map, 'split_test_callbacks', true),
    );
  }

  /// Returns a copy overriding [enabled], [maxComplexity], or
  /// [splitTestCallbacks].
  ComplexityConfig copyWith({
    bool? enabled,
    int? maxComplexity,
    bool? splitTestCallbacks,
  }) => ComplexityConfig(
    enabled: enabled ?? this.enabled,
    maxComplexity: maxComplexity ?? this.maxComplexity,
    splitTestCallbacks: splitTestCallbacks ?? this.splitTestCallbacks,
  );
}

/// Configuration for the max condition operands rule.
class MaxConditionOperandsConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Maximum number of operands in a boolean condition (`&&`/`||`).
  final int maxOperands;

  /// Creates a [MaxConditionOperandsConfig] with [enabled] and [maxOperands].
  const MaxConditionOperandsConfig({this.enabled = true, this.maxOperands = 3});

  /// Parses a [MaxConditionOperandsConfig] from a YAML [map].
  factory MaxConditionOperandsConfig.fromYaml(YamlMap? map) {
    if (map == null) return const MaxConditionOperandsConfig();
    return MaxConditionOperandsConfig(
      enabled: _readBool(map, 'enabled', true),
      maxOperands: _readInt(map, 'max_operands', 3),
    );
  }
}

/// Configuration for a simple boolean-enabled rule.
class SimpleRuleConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Creates a [SimpleRuleConfig] with [enabled].
  const SimpleRuleConfig({this.enabled = true});

  /// Parses a [SimpleRuleConfig] from a YAML [map].
  factory SimpleRuleConfig.fromYaml(YamlMap? map) {
    if (map == null) return const SimpleRuleConfig();
    return SimpleRuleConfig(enabled: _readBool(map, 'enabled', true));
  }
}

/// Configuration for the Dartdoc rule.
class DartdocConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Whether private functions, methods, getters, setters, and operators must
  /// also have Dartdoc.
  final bool includePrivate;

  /// Whether public types (`class`, `enum`, `mixin`, `extension`, `typedef`)
  /// must have Dartdoc.
  final bool requireOnPublicTypes;

  /// Whether public fields, top-level variables, and constants must have
  /// Dartdoc when [forbidOnProperties] is `false`.
  final bool requireOnPublicFields;

  /// Whether every parameter of a documented callable must be referenced via
  /// `[param]`.
  final bool requireParams;

  /// Whether `/** ... */` block doc comments are forbidden in favor of `///`.
  final bool forbidBlockComments;

  /// Whether Javadoc tags (`@param`, `@return`, `@throws`, `@see`) are
  /// forbidden in Dartdoc prose.
  final bool forbidJavadocTags;

  /// Whether Dartdoc comments on fields and top-level variables are forbidden.
  final bool forbidOnProperties;

  /// Whether test files are excluded from Dartdoc checks.
  final bool excludeTestFiles;

  /// Creates a [DartdocConfig] with [enabled], [includePrivate],
  /// [requireOnPublicTypes], [requireOnPublicFields], [requireParams],
  /// [forbidBlockComments], [forbidJavadocTags], [forbidOnProperties], and
  /// [excludeTestFiles].
  const DartdocConfig({
    this.enabled = true,
    this.includePrivate = true,
    this.requireOnPublicTypes = true,
    this.requireOnPublicFields = true,
    this.requireParams = true,
    this.forbidBlockComments = true,
    this.forbidJavadocTags = true,
    this.forbidOnProperties = false,
    this.excludeTestFiles = true,
  });

  /// Parses a [DartdocConfig] from a YAML [map].
  factory DartdocConfig.fromYaml(YamlMap? map) {
    if (map == null) return const DartdocConfig();
    return DartdocConfig(
      enabled: _readBool(map, 'enabled', true),
      includePrivate: _readBool(map, 'include_private', true),
      requireOnPublicTypes: _readBool(map, 'require_on_public_types', true),
      requireOnPublicFields: _readBool(map, 'require_on_public_fields', true),
      requireParams: _readBool(map, 'require_params', true),
      forbidBlockComments: _readBool(map, 'forbid_block_comments', true),
      forbidJavadocTags: _readBool(map, 'forbid_javadoc_tags', true),
      forbidOnProperties: _readBool(map, 'forbid_on_properties', false),
      excludeTestFiles: _readBool(map, 'exclude_test_files', true),
    );
  }
}

/// Configuration for the unused functions rule.
class UnusedFunctionsConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Whether public functions are checked across all scanned files.
  final bool checkPublic;

  /// Glob patterns skipped when checking unused public functions.
  final List<String> excludedPaths;

  /// Creates an [UnusedFunctionsConfig] with [enabled], [checkPublic], and
  /// [excludedPaths].
  const UnusedFunctionsConfig({
    this.enabled = true,
    this.checkPublic = false,
    this.excludedPaths = const [],
  });

  /// Parses an [UnusedFunctionsConfig] from a YAML [map].
  factory UnusedFunctionsConfig.fromYaml(YamlMap? map) {
    if (map == null) return const UnusedFunctionsConfig();
    return UnusedFunctionsConfig(
      enabled: _readBool(map, 'enabled', true),
      checkPublic: _readBool(map, 'check_public', false),
      excludedPaths: _readStringList(map, 'excluded_paths', const []),
    );
  }
}

/// Declarative forbidden code pattern for the conventions rule.
class ForbiddenPattern {
  /// Identifier shown in violation messages.
  final String id;

  /// Literal substring to forbid, if not using [regex].
  final String? pattern;

  /// Regular expression to forbid, if not using [pattern].
  final RegExp? regex;

  /// Custom message explaining why the pattern is forbidden.
  final String message;

  /// Optional glob filter restricting which relative paths are checked.
  final List<String> paths;

  /// Creates a [ForbiddenPattern] identified by [id] with [message], optional
  /// literal [pattern] or [regex], and optional path filter [paths].
  const ForbiddenPattern({
    required this.id,
    this.pattern,
    this.regex,
    required this.message,
    this.paths = const [],
  });

  /// Parses a [ForbiddenPattern] from a YAML [map].
  factory ForbiddenPattern.fromYaml(YamlMap map) {
    final id = _readString(map, 'id', 'forbidden-pattern');
    final rawPattern = map['pattern'] as String?;
    final rawRegex = map['regex'] as String?;
    final message = _readString(map, 'message', 'Forbidden pattern "$id".');
    final paths = _readStringList(map, 'paths', const []);
    return ForbiddenPattern(
      id: id,
      pattern: rawPattern,
      regex: rawRegex == null ? null : RegExp(rawRegex),
      message: message,
      paths: paths,
    );
  }
}

/// Configuration for the project conventions rule.
class ConventionsConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Literal/regex forbidden patterns checked across source files.
  final List<ForbiddenPattern> forbiddenPatterns;

  /// Path substrings that are forbidden in source file paths.
  final List<String> forbiddenPathSegments;

  /// Whether DTO files may declare at most one public class.
  final bool oneDtoClassPerFile;

  /// Glob patterns matching DTO files when [oneDtoClassPerFile] is true.
  final List<String> dtoPaths;

  /// Creates a [ConventionsConfig] with [enabled], [forbiddenPatterns],
  /// [forbiddenPathSegments], [oneDtoClassPerFile], and [dtoPaths].
  const ConventionsConfig({
    this.enabled = true,
    this.forbiddenPatterns = const [],
    this.forbiddenPathSegments = const [],
    this.oneDtoClassPerFile = false,
    this.dtoPaths = const [],
  });

  /// Parses a [ConventionsConfig] from a YAML [map].
  factory ConventionsConfig.fromYaml(YamlMap? map) {
    if (map == null) return const ConventionsConfig();
    final rawPatterns = map['forbidden_patterns'];
    final patterns = <ForbiddenPattern>[
      if (rawPatterns is YamlList)
        for (final entry in rawPatterns)
          if (entry is YamlMap) ForbiddenPattern.fromYaml(entry),
    ];
    return ConventionsConfig(
      enabled: _readBool(map, 'enabled', true),
      forbiddenPatterns: patterns,
      forbiddenPathSegments: _readStringList(
        map,
        'forbidden_path_segments',
        const [],
      ),
      oneDtoClassPerFile: _readBool(map, 'one_dto_class_per_file', false),
      dtoPaths: _readStringList(map, 'dto_paths', const []),
    );
  }
}

/// Configuration for the maximum file length rule.
class MaxFileLinesConfig {
  /// Whether the rule is enabled.
  final bool enabled;

  /// Maximum allowed line count per file.
  final int maxLines;

  /// Whether comment-only lines (`//`, `///`, `/* ... */`) are excluded.
  final bool ignoreComments;

  /// Whether blank/whitespace-only lines are excluded.
  final bool ignoreBlankLines;

  /// Whether test and benchmark files are excluded from file-length checks.
  final bool excludeTestFiles;

  /// Glob patterns skipped by the file-length check.
  final List<String> excludedPaths;

  /// Creates a [MaxFileLinesConfig] with [enabled], [maxLines],
  /// [ignoreComments], [ignoreBlankLines], [excludeTestFiles], and
  /// [excludedPaths].
  const MaxFileLinesConfig({
    this.enabled = true,
    this.maxLines = 500,
    this.ignoreComments = true,
    this.ignoreBlankLines = true,
    this.excludeTestFiles = true,
    this.excludedPaths = const [],
  });

  /// Parses a [MaxFileLinesConfig] from a YAML [map].
  factory MaxFileLinesConfig.fromYaml(YamlMap? map) {
    if (map == null) return const MaxFileLinesConfig();
    return MaxFileLinesConfig(
      enabled: _readBool(map, 'enabled', true),
      maxLines: _readInt(map, 'max_lines', 500),
      ignoreComments: _readBool(map, 'ignore_comments', true),
      ignoreBlankLines: _readBool(map, 'ignore_blank_lines', true),
      excludeTestFiles: _readBool(map, 'exclude_test_files', true),
      excludedPaths: _readStringList(map, 'excluded_paths', const []),
    );
  }

  /// Returns a copy overriding [enabled], [maxLines], [ignoreComments],
  /// [ignoreBlankLines], [excludeTestFiles], or [excludedPaths].
  MaxFileLinesConfig copyWith({
    bool? enabled,
    int? maxLines,
    bool? ignoreComments,
    bool? ignoreBlankLines,
    bool? excludeTestFiles,
    List<String>? excludedPaths,
  }) => MaxFileLinesConfig(
    enabled: enabled ?? this.enabled,
    maxLines: maxLines ?? this.maxLines,
    ignoreComments: ignoreComments ?? this.ignoreComments,
    ignoreBlankLines: ignoreBlankLines ?? this.ignoreBlankLines,
    excludeTestFiles: excludeTestFiles ?? this.excludeTestFiles,
    excludedPaths: excludedPaths ?? this.excludedPaths,
  );
}

/// Complete configuration parsed from `dart_linter.yaml`.
class LinterConfig {
  /// Glob patterns excluded from analysis.
  final List<String> exclude;

  /// Whether the CLI exits non-zero when violations are found.
  final bool failOnViolation;

  /// Default CLI output format (`grouped`, `flat`, `summary`, `json`, `compact-json`).
  final String outputFormat;

  /// Cognitive complexity rule options.
  final ComplexityConfig complexity;

  /// Max condition operands rule options.
  final MaxConditionOperandsConfig maxConditionOperands;

  /// Mergeable `if (...) return` rule options.
  final SimpleRuleConfig mergeableIfReturn;

  /// Consecutive `.where()` rule options.
  final SimpleRuleConfig consecutiveWhere;

  /// `.where((x) => x != null)` rule options.
  final SimpleRuleConfig whereNotNull;

  /// Constant placement rule options.
  final SimpleRuleConfig constantOrder;

  /// Dartdoc completeness rule options.
  final DartdocConfig dartdoc;

  /// Unused functions rule options.
  final UnusedFunctionsConfig unusedFunctions;

  /// Maximum file length rule options.
  final MaxFileLinesConfig maxFileLines;

  /// Same-module extension rule options.
  final SimpleRuleConfig sameModuleExtension;

  /// Conventions rule options.
  final ConventionsConfig conventions;

  final List<RegExp> _excludeMatchers;

  /// Creates a [LinterConfig] with [exclude], [failOnViolation],
  /// [outputFormat], [complexity], [maxConditionOperands],
  /// [mergeableIfReturn], [consecutiveWhere], [whereNotNull],
  /// [constantOrder], [dartdoc], [unusedFunctions], [maxFileLines],
  /// [sameModuleExtension], and [conventions].
  LinterConfig({
    this.exclude = defaultExcludeGlobs,
    this.failOnViolation = true,
    this.outputFormat = 'grouped',
    this.complexity = const ComplexityConfig(),
    this.maxConditionOperands = const MaxConditionOperandsConfig(),
    this.mergeableIfReturn = const SimpleRuleConfig(),
    this.consecutiveWhere = const SimpleRuleConfig(),
    this.whereNotNull = const SimpleRuleConfig(),
    this.constantOrder = const SimpleRuleConfig(),
    this.dartdoc = const DartdocConfig(),
    this.unusedFunctions = const UnusedFunctionsConfig(),
    this.maxFileLines = const MaxFileLinesConfig(),
    this.sameModuleExtension = const SimpleRuleConfig(),
    this.conventions = const ConventionsConfig(),
  }) : _excludeMatchers = exclude.map(compileGlob).toList(growable: false);

  /// Returns a [LinterConfig] with default settings.
  factory LinterConfig.defaults() => LinterConfig();

  /// Parses a [LinterConfig] from YAML [content].
  factory LinterConfig.fromYamlString(String content) {
    final doc = loadYaml(content);
    if (doc is! YamlMap) return LinterConfig.defaults();
    return LinterConfig(
      exclude: _readStringList(doc, 'exclude', defaultExcludeGlobs),
      failOnViolation: _readBool(doc, 'fail_on_violation', true),
      outputFormat: _readString(doc, 'output_format', 'grouped'),
      complexity: ComplexityConfig.fromYaml(_readMap(doc, 'complexity')),
      maxConditionOperands: MaxConditionOperandsConfig.fromYaml(
        _readMap(doc, 'max_condition_operands'),
      ),
      mergeableIfReturn: SimpleRuleConfig.fromYaml(
        _readMap(doc, 'mergeable_if_return'),
      ),
      consecutiveWhere: SimpleRuleConfig.fromYaml(
        _readMap(doc, 'consecutive_where'),
      ),
      whereNotNull: SimpleRuleConfig.fromYaml(_readMap(doc, 'where_not_null')),
      constantOrder: SimpleRuleConfig.fromYaml(_readMap(doc, 'constant_order')),
      dartdoc: DartdocConfig.fromYaml(_readMap(doc, 'dartdoc')),
      unusedFunctions: UnusedFunctionsConfig.fromYaml(
        _readMap(doc, 'unused_functions'),
      ),
      maxFileLines: MaxFileLinesConfig.fromYaml(
        _readMap(doc, 'max_file_lines'),
      ),
      sameModuleExtension: SimpleRuleConfig.fromYaml(
        _readMap(doc, 'same_module_extension'),
      ),
      conventions: ConventionsConfig.fromYaml(_readMap(doc, 'conventions')),
    );
  }

  /// Loads `dart_linter.yaml` from [explicitConfigPath] or by walking up from [targetPath].
  static LinterConfig loadForPath(
    String targetPath, {
    String? explicitConfigPath,
  }) {
    final file = explicitConfigPath != null
        ? File(explicitConfigPath)
        : findConfigFile(targetPath);
    if (file == null || !file.existsSync()) return LinterConfig.defaults();
    return LinterConfig.fromYamlString(file.readAsStringSync());
  }

  /// Walks upward from [startPath] looking for `dart_linter.yaml`.
  static File? findConfigFile(String startPath) {
    var dir = FileSystemEntity.isDirectorySync(startPath)
        ? Directory(p.normalize(p.absolute(startPath)))
        : File(p.normalize(p.absolute(startPath))).parent;
    while (true) {
      final candidate = File(p.join(dir.path, 'dart_linter.yaml'));
      if (candidate.existsSync()) return candidate;
      final parent = dir.parent;
      if (parent.path == dir.path) return null;
      dir = parent;
    }
  }

  /// Returns a copy overriding [complexity] or [maxFileLines].
  LinterConfig copyWith({
    ComplexityConfig? complexity,
    MaxFileLinesConfig? maxFileLines,
  }) => LinterConfig(
    exclude: exclude,
    failOnViolation: failOnViolation,
    outputFormat: outputFormat,
    complexity: complexity ?? this.complexity,
    maxConditionOperands: maxConditionOperands,
    mergeableIfReturn: mergeableIfReturn,
    consecutiveWhere: consecutiveWhere,
    whereNotNull: whereNotNull,
    constantOrder: constantOrder,
    dartdoc: dartdoc,
    unusedFunctions: unusedFunctions,
    maxFileLines: maxFileLines ?? this.maxFileLines,
    sameModuleExtension: sameModuleExtension,
    conventions: conventions,
  );

  /// Whether [relativePath] matches any configured exclusion glob.
  bool isExcluded(String relativePath) {
    final normalized = normalizeRelativePath(relativePath);
    for (final matcher in _excludeMatchers) {
      if (matcher.hasMatch(normalized)) return true;
    }
    return false;
  }
}

/// Converts [path] into a normalized relative POSIX path.
String normalizeRelativePath(String path) => p.posix.normalize(
  path.replaceAll('\\', '/').replaceFirst(RegExp(r'^\./'), ''),
);

/// Returns true when [relativePath] points to a test or benchmark file.
bool isTestPath(String relativePath) {
  final norm = normalizeRelativePath(relativePath);
  if (norm.startsWith('test/') ||
      norm.startsWith('integration_test/') ||
      norm.startsWith('benchmark/')) {
    return true;
  }
  if (norm.contains('/test/') ||
      norm.contains('/integration_test/') ||
      norm.contains('/benchmark/')) {
    return true;
  }
  return norm.endsWith('_test.dart');
}

/// Returns true when [relativePath] matches any glob pattern in [globs].
bool matchesAnyGlob(String relativePath, List<String> globs) {
  final norm = normalizeRelativePath(relativePath);
  for (final glob in globs) {
    if (compileGlob(glob).hasMatch(norm)) return true;
  }
  return false;
}

/// Compiles a POSIX-style [glob] (`**`, `*`, `?`) into a [RegExp].
RegExp compileGlob(String glob) {
  final norm = glob.replaceAll('\\', '/');
  final buffer = StringBuffer('^');
  var i = 0;
  while (i < norm.length) {
    final ch = norm[i];
    if (ch == '*') {
      final isDouble = i + 1 < norm.length && norm[i + 1] == '*';
      i = _appendWildcard(buffer, norm, i, isDouble);
    } else if (ch == '?') {
      buffer.write('[^/]');
      i++;
    } else {
      buffer.write(RegExp.escape(ch));
      i++;
    }
  }
  buffer.write(r'$');
  return RegExp(buffer.toString());
}

/// Appends the regex equivalent of a wildcard at [index] in [norm] to
/// [buffer], using [double] to distinguish `**` from `*`.
int _appendWildcard(StringBuffer buffer, String norm, int index, bool double) {
  if (!double) {
    buffer.write('[^/]*');
    return index + 1;
  }
  final hasSlash = index + 2 < norm.length && norm[index + 2] == '/';
  if (hasSlash) {
    buffer.write('(?:.*/)?');
    return index + 3;
  }
  buffer.write('.*');
  return index + 2;
}

/// Reads a nested [YamlMap] at [key] from [map], or returns `null`.
YamlMap? _readMap(YamlMap map, String key) {
  final value = map[key];
  return value is YamlMap ? value : null;
}

/// Reads a boolean at [key] from [map], returning [fallback] if missing.
bool _readBool(YamlMap map, String key, bool fallback) {
  final value = map[key];
  return value is bool ? value : fallback;
}

/// Reads an integer at [key] from [map], returning [fallback] if missing.
int _readInt(YamlMap map, String key, int fallback) {
  final value = map[key];
  return value is int ? value : fallback;
}

/// Reads a string at [key] from [map], returning [fallback] if missing.
String _readString(YamlMap map, String key, String fallback) {
  final value = map[key];
  return value is String ? value : fallback;
}

/// Reads a string list at [key] from [map], returning [fallback] if missing.
List<String> _readStringList(YamlMap map, String key, List<String> fallback) {
  final value = map[key];
  if (value is! YamlList) return fallback;
  return value.whereType<String>().toList(growable: false);
}
