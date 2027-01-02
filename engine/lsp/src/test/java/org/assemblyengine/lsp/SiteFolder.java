package org.assemblyengine.lsp;

import java.nio.file.Path;

/// The folder a test's client opens, as the system the tests run on writes it. Windows accepts no
/// file address without a drive, so a fixed `file:///site` names a folder only elsewhere.
final class SiteFolder {
  static final Path PATH = Path.of("/site").toAbsolutePath();
  static final String URI = PATH.toUri().toString();

  private SiteFolder() {}
}
