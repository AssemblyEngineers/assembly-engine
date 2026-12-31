package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.language.SiteDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Model hashes cover physical names, while members retain the assembly's local data keys.
class WorldModelHashTest {
  @TempDir Path root;

  @BeforeEach
  void world() throws IOException {
    write("world.ae", "world hall { format = 2 language = 1 }");
    write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    write("bay/part.ae", "cells bay.part {}");
    write("bay/data/value.bin", "value");
  }

  private void write(String path, String text) throws IOException {
    Path target = root.resolve(path);
    Files.createDirectories(target.getParent());
    Files.writeString(target, text);
  }

  @Test
  void hashesBothHeadersAndQualifiedSourceAtTheirVisiblePaths() throws IOException {
    var layout = WorldLayout.open(root);
    var pairs =
        new JsonArray(
            List.of(
                pair(
                    "bay/assembly.ae",
                    """
                    assembly bay {
                      dimension = "minecraft:overworld"
                      bounds = { min = [0, 0, 0] max = [1, 1, 1] }
                    }
                    """),
                pair("bay/data/value.bin", "value"),
                pair("bay/part.ae", "cells bay.part {}\n"),
                pair("world.ae", "world hall {\n  format = 2\n  language = 1\n}\n")));
    var inputs = List.of("bay/data/value.bin");
    assertEquals(Optional.of(Fingerprint.of(pairs).text()), ModelHash.read(layout, inputs));
    write("bay/part.ae", "cells part {}");
    assertNotEquals(Optional.of(Fingerprint.of(pairs).text()), ModelHash.read(layout, inputs));
    for (String path :
        List.of(
            "data/value.bin",
            "other/data/value.bin",
            "bay/data/../part.ae",
            ".ae-world/format.json",
            "bay/assembly.ae")) {
      assertEquals(Optional.empty(), ModelHash.read(layout, List.of(path)));
    }
  }

  @Test
  void historicalHashUsesTheArchivedSpellingAndLogicalPaths(@TempDir Path original)
      throws IOException {
    String header =
        "site hall {\n  # kept\n  dimension = \"minecraft:overworld\"\n  language = 1\n"
            + "  bounds = { min = [0,0,0] max = [1,1,1] }\n}";
    byte[] bytes = header.getBytes(StandardCharsets.UTF_8);
    var data = List.of("data/value.bin");
    assertEquals(Optional.empty(), ModelHash.readImported(WorldLayout.open(root), data, bytes));
    write(
        ".ae-world/format.json",
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + Fingerprint.of(bytes).text()
            + "\",\"assembly\":\"bay\",\"design_paths\":{\"assembly.ae\":\"assembly_design.ae\"},"
            + "\"manifest\":null,\"plans\":{},\"receipts\":0},\"world\":\"hall\"}");
    write("bay/part.ae", "cells part {}");
    write("bay/assembly_design.ae", "cells extra {}");
    Files.writeString(original.resolve("site.ae"), header);
    Files.writeString(original.resolve("part.ae"), "cells part {}");
    Files.writeString(original.resolve("assembly.ae"), "cells extra {}");
    Files.createDirectory(original.resolve("data"));
    Files.writeString(original.resolve("data/value.bin"), "value");
    var layout = WorldLayout.open(root);
    var expected = ModelHash.read(original, data);
    assertTrue(expected.isPresent());
    assertEquals(expected, ModelHash.readImported(layout, data, bytes));
    assertEquals(
        Optional.empty(), ModelHash.readImported(layout, List.of("bay/data/value.bin"), bytes));
    write("bay/part.ae", "cells bay.part {}");
    assertNotEquals(expected, ModelHash.readImported(layout, data, bytes));
    Files.delete(root.resolve("bay/assembly_design.ae"));
    assertEquals(Optional.empty(), ModelHash.readImported(layout, data, bytes));
    write("bay/assembly_design.ae", "cells extra {}");
    write("world.ae", "world hall { format = 2 language = 1 uses = [\"fixture.parts\"] }");
    assertEquals(Optional.empty(), ModelHash.readImported(layout, data, bytes));
  }

  @Test
  void capturesLocalDataAndOnlyVisibleDesignBuffers() throws IOException {
    var layout = WorldLayout.open(root);
    byte[] open = "cells sample {}".getBytes(StandardCharsets.UTF_8);
    var captured =
        SiteDirectory.captureOpen(
            layout,
            List.of(),
            Map.of(
                "bay/new.ae",
                open,
                "bay/data/new.ae",
                open,
                "bay/../other.ae",
                open,
                "other.ae",
                open));
    assertEquals(
        List.of("bay/assembly.ae", "bay/new.ae", "bay/part.ae", "world.ae"),
        List.copyOf(captured.designs().effective().keySet()));
    assertEquals(java.util.Set.of("bay/new.ae"), captured.designs().absent());
    assertEquals(List.of("data/value.bin"), List.copyOf(captured.data().bytes().keySet()));
    assertTrue(captured.data().solved().isEmpty());
  }

  private static JsonArray pair(String path, String text) {
    return new JsonArray(
        List.of(
            new JsonString(path),
            new JsonString(Fingerprint.of(text.getBytes(StandardCharsets.UTF_8)).text())));
  }
}
