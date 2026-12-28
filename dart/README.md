# Dart Linter

Fast, standalone Dart AST linter modeled on [`Shikkanime/linter`](https://github.com/Shikkanime/linter) (`kotlin/`). It runs in a single parse pass per file via `package:analyzer` and can be used as:

- A **CLI** for local checks and CI pipelines
- A **composite GitHub Action** (`action.yml`) requiring no submodule
- A **native `analysis_server_plugin`** (`lib/main.dart`) for live diagnostics in IntelliJ, VS Code, and `dart analyze`

## Rules

| Rule ID | Description | Default |
|---|---|---|
| `cognitive_complexity` | Sonar S3776 cognitive complexity limit per function/method (with `--explain` breakdown and optional splitting of `group()`/`test()` callbacks). | Enabled (max `15`) |
| `max_condition_operands` | Limits boolean operands (`&&`/`\|\|`) inside `if`/`while`/`do-while` conditions. | Enabled (max `3`) |
| `mergeable_if_return` | Flags consecutive simple `if (...) return <same>;` guards that can be combined with `\|\|`. | Enabled |
| `consecutive_where` | Flags chained `.where(...).where(...)` calls. | Enabled |
| `where_not_null` | Flags `.where((x) => x != null)` replaceable by `.nonNulls` / `.whereType<T>()`. | Enabled |
| `constant_order` | Requires `static const` fields before non-const class members and top-level `const` before non-const declarations. | Enabled |
| `dartdoc` | Requires non-empty `///` Dartdoc on public functions, methods, and constructors (skips `@override`, `main`, and tests by default). | Enabled |
| `unused_functions` | Detects dead private functions/methods (including self-recursive dead ones) and optionally cross-file unused public declarations. | Enabled (`check_public: false`) |
| `max_file_lines` | Limits effective code lines per file (ignores blank lines, comments, and test files by default). | Enabled (max `500`) |
| `same_module_extension` | Forbids `extension` blocks targeting types declared in the same module/source-set (exempts cross-package, tests, nullable, specialized generics, and external types). | Enabled |
| `conventions` | Checks forbidden path segments, literal/regex forbidden patterns, and optional one-DTO-class-per-file rules. | Enabled |

Rules already covered by `dart format` and `dart analyze` (formatting, indentation, unused imports, `unnecessary_lambdas`, etc.) are intentionally left to the official Dart tooling.

## Suppressions

Both inline and file-level suppressions are supported using standard Dart comment syntax:

```dart
// ignore: cognitive_complexity
int legacyParser() { ... }

// ignore_for_file: dartdoc, max_condition_operands
```

## Configuration (`dart_linter.yaml`)

Place a `dart_linter.yaml` file at the root of your project or workspace:

```yaml
exclude:
  - "**/*.g.dart"
  - "**/*.freezed.dart"
  - "**/*.proto.dart"
  - "**/*.mocks.dart"
  - "**/.dart_tool/**"
  - "**/build/**"

fail_on_violation: true
output_format: grouped # grouped | flat | summary | json | compact-json

complexity:
  enabled: true
  max_complexity: 15
  split_test_callbacks: true

max_condition_operands:
  enabled: true
  max_operands: 3

mergeable_if_return:
  enabled: true

consecutive_where:
  enabled: true

where_not_null:
  enabled: true

constant_order:
  enabled: true

dartdoc:
  enabled: true
  include_private: true
  require_on_public_types: true
  require_on_public_fields: true
  require_params: true
  forbid_block_comments: true
  forbid_javadoc_tags: true
  forbid_on_properties: false
  exclude_test_files: true

unused_functions:
  enabled: true
  check_public: false
  excluded_paths: []

max_file_lines:
  enabled: true
  max_lines: 500
  ignore_comments: true
  ignore_blank_lines: true
  exclude_test_files: true
  excluded_paths: []

same_module_extension:
  enabled: true

conventions:
  enabled: true
  forbidden_path_segments: []
  one_dto_class_per_file: false
  dto_paths: []
  forbidden_patterns: []
```

## CLI Usage

```bash
dart run bin/dart_linter.dart --explain
dart run bin/dart_linter.dart --paths=lib,test --rules=cognitive_complexity,dartdoc
dart run bin/dart_linter.dart --format=summary --no-fail
dart run bin/dart_linter.dart --format=compact-json --no-fail
dart run bin/dart_linter.dart --check-format --check-analyze
```

## GitHub Action (CI)

```yaml
jobs:
  dart-lint:
    name: Dart Linter
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7

      - name: Run Dart Linter
        uses: Shikkanime/linter@master
        with:
          mode: dart
          dart-working-directory: .
          dart-args: '--explain'
```

Supported inputs: `dart-sdk` (`stable`), `setup-dart` (`true`), `working-directory` (`.`), `args` (`''`), `fail-on-violation` (`true`), `run-format` (`false`), `run-analyze` (`false`).

## Native Analyzer Plugin (`analysis_options.yaml`)

Require Dart 3.13+ and add `dart_linter` under the top-level `plugins:` section:

```yaml
include: package:lints/recommended.yaml

plugins:
  dart_linter:
    git:
      url: https://github.com/Shikkanime/linter.git
      ref: master
      path: dart
```

The plugin automatically discovers `dart_linter.yaml` by walking upward from the analyzed file and caches parsed configurations across edits. Restart the Dart Analysis Server after pulling updates.
