import 'dart:io';

import 'package:dart_linter/src/cli.dart';

/// Thin entrypoint trampoline for the `dart_linter` CLI.
Future<void> main(List<String> args) async {
  exitCode = await runCli(args);
}
