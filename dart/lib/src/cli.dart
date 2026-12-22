import 'dart:io';

import 'package:args/args.dart';

import 'config.dart';
import 'engine.dart';
import 'formatter.dart';
import 'models.dart';

/// Executes the `dart_linter` CLI for [args] and returns a POSIX exit code.
///
/// Writes reports to [out] (defaults to `stdout`), parse or usage errors to
/// [err] (defaults to `stderr`), and resolves paths relative to
/// [workingDirectory] (defaults to `Directory.current.path`).
Future<int> runCli(
  List<String> args, {
  StringSink? out,
  StringSink? err,
  String? workingDirectory,
}) async {
  final stdoutSink = out ?? stdout;
  final stderrSink = err ?? stderr;
  final rootDir = workingDirectory ?? Directory.current.path;
  final parser = _buildArgParser();

  final ArgResults results;
  try {
    results = parser.parse(args);
  } on FormatException catch (e) {
    stderrSink
      ..writeln(e.message)
      ..writeln(parser.usage);
    return 64;
  }

  if (results.flag('help')) {
    stdoutSink
      ..writeln('Usage: dart_linter [options]')
      ..writeln(parser.usage);
    return 0;
  }

  final configResult = _loadAndOverrideConfig(results, rootDir, stderrSink);
  if (configResult == null) return 64;

  final format = _resolveFormat(results, configResult);
  final onlyRules = _parseOnlyRules(results.multiOption('rules'));
  final paths = _parsePaths(results);
  final maxFiles = _parseOptionalInt(results.option('max-files'));

  final files = LinterEngine.collectDartFiles(rootDir, paths);
  final report = LinterEngine.analyzeFiles(
    files,
    rootDir: rootDir,
    config: configResult,
    onlyRules: onlyRules,
  );

  stdoutSink.write(
    formatReport(
      report,
      format: format,
      explain: results.flag('explain'),
      maxFiles: maxFiles,
    ),
  );

  final extraFailed = await _runExtraChecks(
    results: results,
    paths: paths,
    rootDir: rootDir,
    stdoutSink: stdoutSink,
    stderrSink: stderrSink,
  );
  final failed = !report.isClean || extraFailed;
  final noFail = results.flag('no-fail') || !configResult.failOnViolation;
  return (failed && !noFail) ? 1 : 0;
}

/// Runs optional `dart format` and `dart analyze` checks requested by
/// [results] on [paths] within [rootDir], writing output to [stdoutSink] and
/// [stderrSink].
Future<bool> _runExtraChecks({
  required ArgResults results,
  required List<String> paths,
  required String rootDir,
  required StringSink stdoutSink,
  required StringSink stderrSink,
}) async {
  var failed = false;
  if (results.flag('check-format')) {
    final targetPaths = paths.isEmpty ? const ['.'] : paths;
    final ok = await _runSubprocess(
      'dart',
      ['format', '--output=none', '--set-exit-if-changed', ...targetPaths],
      rootDir,
      stdoutSink,
      stderrSink,
    );
    if (!ok) failed = true;
  }
  if (results.flag('check-analyze')) {
    final ok = await _runSubprocess(
      'dart',
      ['analyze', '--fatal-infos', ...paths],
      rootDir,
      stdoutSink,
      stderrSink,
    );
    if (!ok) failed = true;
  }
  return failed;
}

/// Builds the CLI argument parser for `dart_linter`.
ArgParser _buildArgParser() => ArgParser()
  ..addMultiOption(
    'paths',
    help: 'Comma-separated or repeated files/directories to lint.',
  )
  ..addMultiOption(
    'rules',
    help: 'Comma-separated or repeated rule IDs to run.',
  )
  ..addOption('config', help: 'Explicit path to dart_linter.yaml.')
  ..addOption(
    'format',
    allowed: const ['grouped', 'flat', 'summary', 'json', 'compact-json'],
    help: 'Output format.',
  )
  ..addFlag('summary', negatable: false, help: 'Alias for --format=summary.')
  ..addFlag('json', negatable: false, help: 'Alias for --format=json.')
  ..addFlag(
    'explain',
    negatable: false,
    help: 'Show per-increment breakdown for cognitive complexity violations.',
  )
  ..addOption('max-files', help: 'Limit displayed files in grouped output.')
  ..addOption('max-complexity', help: 'Override cognitive complexity limit.')
  ..addOption('max-file-lines', help: 'Override max effective lines per file.')
  ..addFlag(
    'no-fail',
    negatable: false,
    help: 'Always exit with code 0 even when violations exist.',
  )
  ..addFlag(
    'check-format',
    negatable: false,
    help: 'Also run "dart format --output=none --set-exit-if-changed".',
  )
  ..addFlag(
    'check-analyze',
    negatable: false,
    help: 'Also run "dart analyze --fatal-infos".',
  )
  ..addFlag('help', abbr: 'h', negatable: false, help: 'Show usage help.');

/// Loads configuration for [rootDir] from [results] and applies CLI
/// overrides, reporting invalid values to [stderrSink].
LinterConfig? _loadAndOverrideConfig(
  ArgResults results,
  String rootDir,
  StringSink stderrSink,
) {
  final explicitConfig = results.option('config');
  var config = LinterConfig.loadForPath(
    rootDir,
    explicitConfigPath: explicitConfig,
  );
  final maxComplexity = _parsePositiveIntOption(
    results,
    'max-complexity',
    stderrSink,
  );
  if (maxComplexity.invalid) return null;
  if (maxComplexity.value != null) {
    config = config.copyWith(
      complexity: config.complexity.copyWith(
        maxComplexity: maxComplexity.value,
      ),
    );
  }
  final maxFileLines = _parsePositiveIntOption(
    results,
    'max-file-lines',
    stderrSink,
  );
  if (maxFileLines.invalid) return null;
  if (maxFileLines.value != null) {
    config = config.copyWith(
      maxFileLines: config.maxFileLines.copyWith(maxLines: maxFileLines.value),
    );
  }
  return config;
}

/// Parses optional positive integer CLI option [optionName] from [results],
/// writing validation errors to [stderrSink].
({int? value, bool invalid}) _parsePositiveIntOption(
  ArgResults results,
  String optionName,
  StringSink stderrSink,
) {
  final raw = results.option(optionName);
  if (raw == null) return (value: null, invalid: false);
  final parsed = int.tryParse(raw);
  if (parsed == null || parsed <= 0) {
    stderrSink.writeln('Invalid --$optionName value: $raw');
    return (value: null, invalid: true);
  }
  return (value: parsed, invalid: false);
}

/// Resolves the output format from [results] or falls back to [config].
String _resolveFormat(ArgResults results, LinterConfig config) {
  if (results.flag('json')) return 'json';
  if (results.flag('summary')) return 'summary';
  return results.option('format') ?? config.outputFormat;
}

/// Parses comma-separated rule identifiers from [rawValues].
Set<String>? _parseOnlyRules(List<String> rawValues) {
  if (rawValues.isEmpty) return null;
  final result = <String>{};
  for (final raw in rawValues) {
    for (final part in raw.split(',')) {
      final trimmed = part.trim();
      if (trimmed.isNotEmpty) result.add(normalizeRuleName(trimmed));
    }
  }
  return result.isEmpty ? null : result;
}

/// Collects target paths from `--paths` and positional arguments in [results].
List<String> _parsePaths(ArgResults results) {
  final paths = <String>[];
  for (final raw in results.multiOption('paths')) {
    for (final part in raw.split(',')) {
      final trimmed = part.trim();
      if (trimmed.isNotEmpty) paths.add(trimmed);
    }
  }
  paths.addAll(results.rest);
  return paths;
}

/// Parses [raw] as an integer, returning `null` when absent or invalid.
int? _parseOptionalInt(String? raw) => raw == null ? null : int.tryParse(raw);

/// Runs [executable] with [arguments] in [workingDirectory], forwarding
/// stdout to [out] and stderr to [err].
Future<bool> _runSubprocess(
  String executable,
  List<String> arguments,
  String workingDirectory,
  StringSink out,
  StringSink err,
) async {
  final result = await Process.run(
    executable,
    arguments,
    workingDirectory: workingDirectory,
  );
  if (result.stdout is String && (result.stdout as String).isNotEmpty) {
    out.write(result.stdout);
  }
  if (result.stderr is String && (result.stderr as String).isNotEmpty) {
    err.write(result.stderr);
  }
  return result.exitCode == 0;
}
