package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// The tool request reader distinguishes operation shapes before resolving their bindings.
class ToolRequestTest {
  @Test
  void readsAllSevenOperationsWithTheirOwnFields() {
    var begin =
        ToolRequest.read(
            "ae/tool/begin",
            json(
                "{\"component\":\"c\",\"tool\":\"t\",\"target\":{\"path\":\"a.ae\",\"start\":{\"line\":2,\"character\":3},\"snapshot\":\"s\"}}"));
    assertEquals(
        "s",
        assertInstanceOf(ToolRequest.Begin.class, begin.orElseThrow())
            .target()
            .snapshot()
            .orElseThrow());
    var scratch =
        ToolRequest.read(
            "ae/tool/scratch",
            json(
                "{\"component\":\"c\",\"tool\":\"t\",\"path\":\"a.ae\",\"kind\":\"k\",\"name\":\"n\"}"));
    assertEquals("n", assertInstanceOf(ToolRequest.Scratch.class, scratch.orElseThrow()).name());
    var point = json("{\"session\":\"4\",\"handle\":\"h\",\"index\":2,\"position\":[-1,2,3]}");
    assertEquals(
        new Point(-1, 2, 3),
        assertInstanceOf(
                ToolRequest.Move.class, ToolRequest.read("ae/tool/move", point).orElseThrow())
            .position());
    assertInstanceOf(
        ToolRequest.Insert.class, ToolRequest.read("ae/tool/insert", point).orElseThrow());
    assertInstanceOf(
        ToolRequest.Remove.class, ToolRequest.read("ae/tool/remove", point).orElseThrow());
    var terminal = json("{\"session\":\"4\"}");
    assertInstanceOf(
        ToolRequest.Commit.class, ToolRequest.read("ae/tool/commit", terminal).orElseThrow());
    assertInstanceOf(
        ToolRequest.Cancel.class, ToolRequest.read("ae/tool/cancel", terminal).orElseThrow());
  }

  @Test
  void rejectsMistypedOrOutOfRangeFields() {
    assertTrue(
        ToolRequest.read(
                "ae/tool/begin",
                json(
                    "{\"component\":\"c\",\"tool\":\"t\",\"target\":{\"path\":\"a\",\"start\":{\"line\":0,\"character\":0},\"snapshot\":null}}"))
            .isEmpty());
    assertEquals(
        2147483648L,
        assertInstanceOf(
                ToolRequest.Move.class,
                ToolRequest.read(
                        "ae/tool/move",
                        json(
                            "{\"session\":\"1\",\"handle\":\"h\",\"index\":2147483648,\"position\":[1,2,3]}"))
                    .orElseThrow())
            .key()
            .index());
    assertTrue(
        ToolRequest.read(
                "ae/tool/move",
                json("{\"session\":\"1\",\"handle\":\"h\",\"index\":\"1\",\"position\":[1,2,3]}"))
            .isEmpty());
    assertTrue(
        ToolRequest.read(
                "ae/tool/insert",
                json("{\"session\":\"1\",\"handle\":\"h\",\"index\":0,\"position\":[1,2]}"))
            .isEmpty());
  }

  private static JsonValue json(String value) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(value.getBytes(StandardCharsets.UTF_8)))
        .value();
  }
}
