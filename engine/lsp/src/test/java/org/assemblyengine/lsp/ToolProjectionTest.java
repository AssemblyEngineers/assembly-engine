package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.MemberEdit;
import org.junit.jupiter.api.Test;

/// Tool edits use the same initialization and position conversion as the editor.
class ToolProjectionTest {
  @Test
  void convertsPositionsWithTheNegotiatedEncodingAndProjectsTheEdit() {
    var params =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString("file:///site"),
                "capabilities",
                new JsonObject(
                    Map.of(
                        "general",
                        new JsonObject(
                            Map.of(
                                "positionEncodings",
                                new JsonArray(List.of(new JsonString("utf-32")))))))));
    var projection = ToolProjection.from(params).orElseThrow();
    byte[] source = "😀block".getBytes(StandardCharsets.UTF_8);
    var start = new Place.Position("a.ae", 1, 2);
    var end = new Place.Position("a.ae", 1, 7);
    assertEquals(
        new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(1))),
        projection.position(source, start).orElseThrow());
    var edit =
        projection.edit(
            new MemberEdit.Edited(start, end, "replacement", Optional.empty()),
            source,
            new JsonInteger(7));
    var document = (JsonArray) edit.members().get("documentChanges");
    var change = (JsonObject) document.elements().getFirst();
    assertEquals(
        new JsonObject(
            Map.of("uri", new JsonString("file:///site/a.ae"), "version", new JsonInteger(7))),
        change.members().get("textDocument"));
  }
}
