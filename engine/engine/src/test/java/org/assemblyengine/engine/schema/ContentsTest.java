package org.assemblyengine.engine.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins how [Contents] reads optional payloads and refuses invalid content.
class ContentsTest {
  private static Tree tree(String json) {
    var result = CanonicalJson.read(json.getBytes(StandardCharsets.UTF_8));
    JsonValue value = ((ReadResult.Accepted) result).value();
    return Tree.of(value, Cause.INVALID_MEMBERS, "contents.json", "test path");
  }

  @Test
  void readsAndWritesContentWithoutPayload() {
    var content = Contents.read(tree("{\"block\":\"minecraft:stone\",\"properties\":{}}"));

    assertEquals(new Content.Plain("minecraft:stone", Map.of()), content);
    assertEquals(
        tree("{\"block\":\"minecraft:stone\",\"properties\":{}}").value(), Contents.write(content));
  }

  @Test
  void readsAndWritesContentWithPayload() {
    var content =
        Contents.read(
            tree(
                "{\"block\":\"minecraft:chest\",\"payload\":\"CgAACQAFSXRlbXMAAAAAAAA=\","
                    + "\"properties\":{\"facing\":\"north\"}}"));

    assertEquals(
        new Content.WithPayload(
            "minecraft:chest", Map.of("facing", "north"), "CgAACQAFSXRlbXMAAAAAAAA="),
        content);
    assertEquals(
        tree("{\"block\":\"minecraft:chest\",\"payload\":\"CgAACQAFSXRlbXMAAAAAAAA=\","
                + "\"properties\":{\"facing\":\"north\"}}")
            .value(),
        Contents.write(content));
  }

  @Test
  void refusesNullPayloadAsPresentWithItsContext() {
    assertRefusal(
        "{\"block\":\"minecraft:chest\",\"payload\":null,\"properties\":{}}",
        "contents.json /payload must be a string");
  }

  @Test
  void refusesNonStringPayloadWithItsContext() {
    assertRefusal(
        "{\"block\":\"minecraft:chest\",\"payload\":7,\"properties\":{}}",
        "contents.json /payload must be a string");
  }

  @Test
  void preservesTheModelFailureWhenPayloadIsNotBase64() {
    Abort abort =
        assertThrows(
            Abort.class,
            () ->
                Contents.read(
                    tree(
                        "{\"block\":\"minecraft:chest\",\"payload\":\"bad\","
                            + "\"properties\":{}}")));

    assertEquals(
        "contents.json the file is not accepted: must be base64 with padding",
        abort.refusal().reason());
    assertEquals(Cause.INVALID_MEMBERS, abort.refusal().cause());
    assertEquals("must be base64 with padding", abort.getCause().getMessage());
    assertEquals("test path", abort.refusal().file().orElseThrow());
  }

  @Test
  void checksBlockBeforePropertiesAndPayload() {
    assertRefusal(
        "{\"block\":7,\"payload\":7,\"properties\":{\"facing\":false}}",
        "contents.json /block must be a string");
  }

  @Test
  void checksPropertiesBeforePayload() {
    assertRefusal(
        "{\"block\":\"minecraft:chest\",\"payload\":7,\"properties\":{\"facing\":false}}",
        "contents.json /properties/facing must be a string");
  }

  private static void assertRefusal(String json, String reason) {
    Abort abort = assertThrows(Abort.class, () -> Contents.read(tree(json)));

    assertEquals(Cause.INVALID_MEMBERS, abort.refusal().cause());
    assertEquals(reason, abort.refusal().reason());
    assertEquals("test path", abort.refusal().file().orElseThrow());
  }
}
