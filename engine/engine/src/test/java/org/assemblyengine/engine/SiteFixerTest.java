package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Recheck the original site before writing any of the repaired files.
class SiteFixerTest {
  @Test
  void aChangedLaterFileStopsEveryWrite(@TempDir Path root) throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var first = Files.writeString(root.resolve("bay/a.ae"), "pulse first { size: 1 }");
    var later = Files.writeString(root.resolve("bay/b.ae"), "pulse second { size: 2 }");
    var fixer = new SiteFixer(WorldLayout.open(root));

    var failure =
        assertThrows(
            EngineIoException.class,
            () ->
                fixer.fix(
                    (done, total) -> {
                      if (done == total) {
                        try {
                          Files.writeString(later, "pulse second { size = 3 }");
                        } catch (IOException e) {
                          throw new UncheckedIOException(e);
                        }
                      }
                    },
                    _ -> {}));

    assertEquals("bay/b.ae", failure.path());
    assertEquals("pulse first { size: 1 }", Files.readString(first));
    assertEquals("pulse second { size = 3 }", Files.readString(later));
  }
}
