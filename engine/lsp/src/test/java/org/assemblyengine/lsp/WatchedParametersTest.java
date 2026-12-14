package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Tests atomic parsing of watched-file changes.
class WatchedParametersTest {
  @Test
  void retainsRawPathsAndRefusesAnInvalidChange() {
    var accepted =
        value("{\"changes\":[{\"uri\":\"file:///site/a/../site.ae\",\"type\":2,\"extra\":true}]}");
    assertEquals(
        List.of(Path.of("/site/a/../site.ae")), WatchedParameters.read(accepted).orElseThrow());
    var invalid =
        value(
            "{\"changes\":[{\"uri\":\"file:///site/site.ae\",\"type\":2},{\"uri\":\"file:///site/data/x\",\"type\":4}]}");
    assertTrue(WatchedParameters.read(invalid).isEmpty());
  }

  private static JsonValue value(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }
}
