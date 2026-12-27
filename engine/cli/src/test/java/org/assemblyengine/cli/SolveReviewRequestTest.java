package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Request decoding precedes artifact access and the checks of the proposed edits.
class SolveReviewRequestTest {
  @TempDir Path site;

  /// Retains order and unsaved effective text, including a new document and an open kit.
  @Test
  void preservesOpenTextsAndVersions() throws IOException {
    Path kit = Files.createDirectories(site.resolve("data")).resolve("tile.aekit");
    Files.writeString(kit, "saved");
    var request =
        read(
            """
            {"offers":[{},{}],"open":{
              "new.ae":{"version":7,"text":"😀"},
              "data/tile.aekit":{"version":-1,"text":"buffer"}
            }}
            """);
    assertEquals(
        List.of(new JsonObject(java.util.Map.of()), new JsonObject(java.util.Map.of())),
        request.offers());
    var design = Objects.requireNonNull(request.open().get("new.ae"));
    assertEquals(new JsonInteger(7), design.version());
    assertArrayEquals("😀".getBytes(StandardCharsets.UTF_8), design.source().bytes());
    var held = Objects.requireNonNull(request.open().get("data/tile.aekit"));
    assertEquals(new JsonInteger(-1), held.version());
    assertArrayEquals("buffer".getBytes(StandardCharsets.UTF_8), held.source().bytes());
    assertTrue(Files.notExists(site.resolve("new.ae")));
    assertEquals("saved", Files.readString(kit));
  }

  /// A malformed body cannot fall back to an empty set of guards or a disk-only capture.
  @Test
  void refusesMissingOrAmbiguousInputs() {
    for (var text :
        List.of(
            "",
            "{}",
            "{\"offers\":[{}]}",
            "{\"offers\":[],\"open\":{}}",
            "{\"offers\":[null],\"open\":{}}",
            "{\"offers\":[{}],\"open\":{},\"open\":{}}",
            "{\"offers\":[{}],\"open\":{},\"extra\":true}",
            "{\"offers\":[{}],\"open\":{}}{}",
            "{\"offers\":[{}],\"open\":{\"a.ae\":{\"version\":2147483648,\"text\":\"\"}}}",
            "{\"offers\":[{}],\"open\":{\"a.ae\":{\"version\":1}}}")) {
      assertThrows(IllegalArgumentException.class, () -> read(text), text);
    }
  }

  /// Neither a path escape nor a different spelling may stand for the same open file.
  @Test
  void rejectsInvalidDocumentIdentities() {
    for (var name :
        List.of(
            "../outside.ae",
            "a/../inside.ae",
            "/root.ae",
            ".ae/jobs/a.ae",
            "data/solved/a.aekit")) {
      var text = "{\"offers\":[{}],\"open\":{\"" + name + "\":{\"version\":1,\"text\":\"\"}}}";
      assertThrows(IllegalArgumentException.class, () -> read(text), name);
    }
  }

  private SolveReviewRequest read(String text) throws IOException {
    return SolveReviewRequest.read(
        site, new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
  }
}
