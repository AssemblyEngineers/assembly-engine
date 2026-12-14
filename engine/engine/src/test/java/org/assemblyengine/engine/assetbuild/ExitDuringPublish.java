package org.assemblyengine.engine.assetbuild;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// The program of a process that ends in the middle of writing an archive: the body of its only
/// entry calls `System.exit`. The test that starts it checks that the exit left no scratch file.
public final class ExitDuringPublish {
  private ExitDuringPublish() {}

  /// Writes `out/a.zip` in the site given as the first argument, and exits with status 3 while it
  /// does.
  public static void main(String[] arguments) throws IOException {
    Path site = Path.of(arguments[0]);
    Files.createDirectories(site.resolve("out"));
    var entry =
        new ZipLayout.Item(
            "assembly-assets.json",
            1,
            0,
            out -> {
              System.exit(3);
            });

    ArchivePublisher.publish(site, "out/a.zip", List.of(entry));
  }
}
