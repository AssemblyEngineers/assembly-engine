package org.assemblyengine.authoring;

import java.util.List;

/// The packages of the two APIs a part is written against. A part may hold a class in none of them,
/// and its class loader takes a class in one of them from the worker's own class loader, so every
/// part sees one set of API classes. The worker also runs on the class path, where no module
/// descriptor says what an API exports, so the packages are constants a test holds to the modules.
final class ApiPackages {
  /// The packages the extension API exports.
  static final List<String> EXTENSION =
      List.of(
          "org.assemblyengine.extension.api",
          "org.assemblyengine.extension.api.kit",
          "org.assemblyengine.extension.api.lowering",
          "org.assemblyengine.extension.api.read",
          "org.assemblyengine.extension.api.report",
          "org.assemblyengine.extension.api.rule",
          "org.assemblyengine.extension.api.space");

  /// The packages the authoring API exports.
  static final List<String> AUTHORING = List.of("org.assemblyengine.authoring.api");

  private ApiPackages() {}

  /// Whether a package is one of either API.
  static boolean contains(String pkg) {
    return EXTENSION.contains(pkg) || AUTHORING.contains(pkg);
  }

  /// The package of a binary name, empty for the unnamed package.
  static String packageOf(String binaryName) {
    int dot = binaryName.lastIndexOf('.');
    return dot < 0 ? "" : binaryName.substring(0, dot);
  }
}
