import 'package:path/path.dart' as p;

import '../config.dart';

/// Caches parsed `dart_linter.yaml` configs for the native analyzer plugin.
class PluginConfigCache {
  final Map<String, ({DateTime modified, LinterConfig config})> _cache = {};

  /// Loads the [LinterConfig] governing [filePath], plus its relative path.
  ({LinterConfig config, String relativePath}) resolve(String filePath) {
    final configFile = LinterConfig.findConfigFile(filePath);
    if (configFile == null) {
      return (
        config: LinterConfig.defaults(),
        relativePath: normalizeRelativePath(p.basename(filePath)),
      );
    }

    final rootDir = configFile.parent.path;
    final relativePath = normalizeRelativePath(
      p.relative(filePath, from: rootDir),
    );
    final modified = configFile.lastModifiedSync();
    final cached = _cache[configFile.path];
    if (cached != null && cached.modified == modified) {
      return (config: cached.config, relativePath: relativePath);
    }

    final loaded = LinterConfig.fromYamlString(configFile.readAsStringSync());
    _cache[configFile.path] = (modified: modified, config: loaded);
    return (config: loaded, relativePath: relativePath);
  }

  /// Clears cached configuration entries.
  void clear() => _cache.clear();
}
