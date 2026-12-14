package org.assemblyengine.engine.assetbuild;

import java.util.List;

/// Which entry names of a source the build reads: the block states, models and textures it takes,
/// the jars nested in a mod, and the version file of a client jar.
final class AssetNames {
  /// The version file of a client jar.
  static final String VERSION = "version.json";

  private static final String ASSETS = "assets/";
  private static final List<String> NESTED_FOLDERS = List.of("META-INF/jars/", "META-INF/jarjar/");
  private static final String JAR = ".jar";

  private AssetNames() {}

  /// Whether the archive takes an entry of this name: `assets/<namespace>/blockstates/<path>.json`,
  /// `models/<path>.json` or `textures/<path>.png`, where the namespace is made of the characters
  /// `a` to `z`, `0` to `9`, `_`, `-` and `.`, the path of one or more such names joined by `/`,
  /// and no name is `.` or `..`. The extension is lowercase.
  static boolean takes(String name) {
    if (!name.startsWith(ASSETS)) {
      return false;
    }

    String[] parts = name.substring(ASSETS.length()).split("/", -1);
    if (parts.length < 3 || !isName(parts[0])) {
      return false;
    }

    String extension = extension(parts[1]);
    String file = parts[parts.length - 1];
    if (extension.isEmpty() || !file.endsWith(extension)) {
      return false;
    }

    for (int i = 2; i < parts.length - 1; i++) {
      if (!isName(parts[i])) {
        return false;
      }
    }
    return isName(file.substring(0, file.length() - extension.length()));
  }

  /// Whether the entry is a jar nested in a mod: a name in `META-INF/jars` or `META-INF/jarjar`
  /// that ends in `.jar`, with no folder below.
  static boolean isNestedJar(String name) {
    for (String folder : NESTED_FOLDERS) {
      if (name.startsWith(folder)) {
        String file = name.substring(folder.length());
        return file.endsWith(JAR) && file.indexOf('/') < 0;
      }
    }
    return false;
  }

  /// The extension of the files of an asset kind, or nothing for a name that is no kind.
  private static String extension(String kind) {
    return switch (kind) {
      case "blockstates", "models" -> ".json";
      case "textures" -> ".png";
      default -> "";
    };
  }

  /// Whether a name of a namespace or a path is one or more characters of the allowed ones and is
  /// neither `.` nor `..`.
  private static boolean isName(String name) {
    if (name.isEmpty() || name.equals(".") || name.equals("..")) {
      return false;
    }
    return name.chars().allMatch(AssetNames::isAllowed);
  }

  private static boolean isAllowed(int c) {
    return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
  }
}
