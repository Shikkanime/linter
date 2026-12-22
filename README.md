# Shikkanime Linter

Unified monorepo housing Shikkanime's native static analysis linters for **Kotlin** and **Dart**, sharing a single rule specification and composite GitHub Action while preserving native runtime performance and IDE integration.

## Repository Layout

| Path | Description |
|---|---|
| [`spec/rules.yaml`](spec/rules.yaml) | Canonical shared rule contract, default thresholds, output formats, and Kotlin/Dart matrix. |
| [`action.yml`](action.yml) | Unified composite GitHub Action (`auto`, `kotlin`, `dart`, or `all`). |
| [`kotlin/`](kotlin/README.md) | Zero-dependency Gradle plugin (`id("kotlin-linter")`) running in a single streaming pass. |
| [`dart/`](dart/README.md) | Dart AST CLI + native `analysis_server_plugin` (`package:analyzer`). |

## GitHub Action (CI)

```yaml
jobs:
  lint:
    name: Linter
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7

      - name: Run Linter
        uses: Shikkanime/linter@master
        with:
          mode: auto # auto | kotlin | dart | all
```

Sub-actions remain available directly at `Shikkanime/linter/kotlin@master` and `Shikkanime/linter/dart@master`.

## Using the Kotlin Gradle Plugin

Mount this monorepo as a submodule (or include it locally via `includeBuild`):

```bash
git submodule add -b master https://github.com/Shikkanime/linter.git tools/linter
```

```kotlin
// settings.gradle.kts
pluginManagement {
    if (file("tools/linter/kotlin/settings.gradle.kts").isFile)
        includeBuild("tools/linter/kotlin")
}

// build.gradle.kts
plugins {
    id("kotlin-linter")
}
```

See [`kotlin/README.md`](kotlin/README.md) for all tasks and options.

## Using the Dart Linter & Native Analyzer Plugin

Add the native `analysis_server_plugin` in `analysis_options.yaml` (Dart 3.13+):

```yaml
include: package:lints/recommended.yaml

plugins:
  dart_linter:
    git:
      url: https://github.com/Shikkanime/linter.git
      ref: master
      path: dart
```

Configure rules in `dart_linter.yaml` and run the CLI via `dart run <path>/dart/bin/dart_linter.dart --explain`. See [`dart/README.md`](dart/README.md) for all rules and flags.

## History

This monorepo merged `Shikkanime/kotlin-linter` and `Shikkanime/dart-linter` via `git subtree`, preserving the full commit history of both projects. Those legacy repositories are archived read-only.
