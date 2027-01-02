package org.assemblyengine.lsp;

import java.nio.file.Path;

/// The folder a test's client opens, as the system the tests run on writes it. Windows accepts no
/// file address without a drive, so a fixed `file:///site` names a folder only elsewhere.
final class SiteFolder {
  static final Path PATH = Path.of("/site").toAbsolutePath();
  // The address of a path ends with a slash if a folder is there, and a machine may have this one.
  static final String URI = PATH.getRoot().toUri() + "site";

  private SiteFolder() {}
}
