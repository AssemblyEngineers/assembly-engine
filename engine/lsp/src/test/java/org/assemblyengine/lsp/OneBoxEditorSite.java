package org.assemblyengine.lsp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// Installs the one-box editor fixture and the stored files selected by its input prefixes.
final class OneBoxEditorSite {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  private static final List<String> FILES =
      List.of(
          "site.ae",
          "floor.ae",
          ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json",
          ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");

  private OneBoxEditorSite() {}

  static void copyTo(Path site) throws IOException {
    for (String path : FILES) {
      Path target = site.resolve(path);
      Files.createDirectories(target.getParent());
      Files.copy(FIXTURE.resolve(path), target);
    }
  }
}
