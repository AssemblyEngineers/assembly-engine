package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.serve.Delivery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Current open and closed text remain separate from the captured binding.
class ToolTextTest {
  @TempDir Path site;

  @Test
  void readsTheAcceptedBufferOrTheCurrentClosedFile() throws Exception {
    Files.writeString(site.resolve("a.ae"), "disk");
    var buffer =
        new JsonObject(
            Map.of(
                "path",
                new JsonString("a.ae"),
                "text",
                new JsonString("open"),
                "version",
                new JsonInteger(9)));
    var open =
        ToolText.read(site, "a.ae", new Delivery.Current(JsonNull.NULL, List.of(buffer)))
            .orElseThrow();
    assertArrayEquals("open".getBytes(StandardCharsets.UTF_8), open.source().bytes());
    assertEquals(new JsonInteger(9), open.version());
    var closed =
        ToolText.read(site, "a.ae", new Delivery.Current(JsonNull.NULL, List.of())).orElseThrow();
    assertArrayEquals("disk".getBytes(StandardCharsets.UTF_8), closed.source().bytes());
    assertEquals(JsonNull.NULL, closed.version());
    Files.delete(site.resolve("a.ae"));
    assertTrue(
        ToolText.read(site, "a.ae", new Delivery.Current(JsonNull.NULL, List.of())).isEmpty());
  }
}
