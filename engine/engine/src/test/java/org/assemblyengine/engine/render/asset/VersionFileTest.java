package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the `id` of a version file: it is read from a JSON object accepted as an asset file, and a
/// file that is no JSON, no object, repeats a member name at any depth, or has no `id` that is a
/// string gives none.
class VersionFileTest {
  private static Optional<String> id(String json) {
    return VersionFile.id(json.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void theIdIsTheStringMemberOfAnObject() {
    assertEquals(Optional.of("1.20.1"), id("{\"name\":\"x\",\"id\":\"1.20.1\",\"n\":22.5}"));
    assertEquals(Optional.of("a\"b"), id("{\"id\":\"a\\u0022b\"}"));
  }

  @Test
  void aFileThatIsNotAcceptedOrHasNoStringIdGivesNone() {
    assertEquals(Optional.empty(), id(""));
    assertEquals(Optional.empty(), id("not json"));
    assertEquals(Optional.empty(), id("[{\"id\":\"1.20.1\"}]"));
    assertEquals(Optional.empty(), id("{\"name\":\"1.20.1\"}"));
    assertEquals(Optional.empty(), id("{\"id\":20}"));
    assertEquals(Optional.empty(), id("{\"id\":\"1.20.1\",\"id\":\"1.20.1\"}"));
    assertEquals(Optional.empty(), id("{\"id\":\"1.20.1\",\"a\":{\"b\":1,\"b\":2}}"));
  }
}
