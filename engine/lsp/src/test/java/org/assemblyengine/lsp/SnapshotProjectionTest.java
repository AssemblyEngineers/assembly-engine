package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.EditorResult.Box;
import org.assemblyengine.engine.core.EditorResult.Cell;
import org.assemblyengine.engine.core.EditorResult.Element;
import org.assemblyengine.engine.core.EditorResult.Role;
import org.assemblyengine.engine.core.EditorResult.Source;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.lsp.SnapshotProjection.Freshness;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CellRuns;
import org.junit.jupiter.api.Test;

/// Tests the wire shape of retained elements and precomposition cell runs.
class SnapshotProjectionTest {
  @Test
  void projectsEveryRetainedValueTypeAndPartMembers() {
    var start = new Place.Position("site.ae", 1, 1);
    var end = new Place.Position("site.ae", 1, 2);
    var types = new LinkedHashMap<String, String>();
    types.put("integer", "INTEGER");
    types.put("number", "NUMBER");
    types.put("resource", "RESOURCE_ID");
    types.put("element", "ELEMENT");
    types.put("file", "DATA_FILE");
    types.put("box", "BOX");
    types.put("positions", "POSITIONS");
    types.put("elements", "ELEMENTS");
    types.put("on", "ELEMENT");
    types.put("slot", "SLOT");
    var coordinates =
        new JsonArray(List.of(new JsonInteger(1), new JsonInteger(2), new JsonInteger(3)));
    var jsonValues =
        List.<org.assemblyengine.canonical.json.JsonValue>of(
            new JsonInteger(5),
            new JsonString("1/2"),
            new JsonString("minecraft:stone"),
            new JsonString("host"),
            new JsonString("data.txt"),
            new JsonObject(Map.of("min", coordinates, "max", coordinates)),
            new JsonArray(List.of(coordinates)),
            new JsonArray(List.of(new JsonString("host"))),
            new JsonString("host"),
            new JsonString("top"));
    var values = new LinkedHashMap<String, EditorResult.Value>();
    int index = 0;
    for (String name : types.keySet()) {
      values.put(name, new EditorResult.Value(jsonValues.get(index++), start, end));
    }
    var kind =
        new EditorResult.Kind(
            "example",
            "part",
            types,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var element =
        new Element(
            "p",
            "part",
            "example",
            start,
            end,
            start,
            end,
            Optional.empty(),
            Optional.empty(),
            values);
    var entry = new BoundSnapshot.Entry(element, Optional.empty());
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of(),
            Map.of("site.ae", new Source("x".getBytes(StandardCharsets.UTF_8))),
            List.of(entry),
            Optional.of(1),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            List.of(),
            Optional.empty());

    var result =
        SnapshotProjection.members(snapshot, entry, Encoding.UTF32, Freshness.CURRENT)
            .orElseThrow();
    var members = ((JsonArray) result.members().get("members")).elements();
    assertEquals(
        List.copyOf(types.keySet()),
        members.stream()
            .map(value -> ((JsonString) ((JsonObject) value).members().get("name")).value())
            .toList());
    assertEquals(
        jsonValues,
        members.stream().map(value -> ((JsonObject) value).members().get("value")).toList());
    assertEquals(new JsonString("SLOT"), ((JsonObject) members.getLast()).members().get("type"));
  }

  @Test
  void projectsDeclaredMembersInOrderWithFieldsChoicesAndAbsentValues() {
    var start = new Place.Position("site.ae", 1, 3);
    var end = new Place.Position("site.ae", 1, 4);
    var types = new LinkedHashMap<String, String>();
    types.put("mode", "CHOICE");
    types.put("rows", "RECORDS");
    types.put("count", "INTEGER");
    var style = new EditorResult.Field("style", "CHOICE", List.of("plain", "fancy"));
    var slope = new EditorResult.Field("slope", "NUMBER", true, List.of());
    var anchor = new EditorResult.Field("anchor", "ELEMENT", true, List.of());
    var kind =
        new EditorResult.Kind(
            "example",
            "deck",
            types,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("count"),
            Map.of("mode", List.of("one", "two")),
            Map.of("rows", List.of(style, slope, anchor)));

    var completeRow =
        new JsonObject(
            Map.of(
                "style",
                new JsonString("plain"),
                "slope",
                new JsonString("1/3"),
                "anchor",
                new JsonString("north-pier")));
    var sparseRow = new JsonObject(Map.of("style", new JsonString("fancy")));
    var recordValues = new JsonArray(List.of(completeRow, sparseRow));
    var element =
        new Element(
            "d",
            "deck",
            "example",
            start,
            end,
            start,
            end,
            Optional.empty(),
            Optional.empty(),
            Map.of(
                "mode",
                new EditorResult.Value(new JsonString("two"), start, end),
                "rows",
                new EditorResult.Value(recordValues, start, end)));
    var entry = new BoundSnapshot.Entry(element, Optional.empty());
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of("site.ae", 4),
            Map.of("site.ae", new Source("😀 x".getBytes(StandardCharsets.UTF_8))),
            List.of(entry),
            Optional.of(7),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            List.of(),
            Optional.empty());

    var result =
        SnapshotProjection.members(snapshot, entry, Encoding.UTF32, Freshness.CURRENT)
            .orElseThrow();
    var members = ((JsonArray) result.members().get("members")).elements();
    assertEquals(
        List.of("mode", "rows", "count"),
        members.stream()
            .map(value -> ((JsonString) ((JsonObject) value).members().get("name")).value())
            .toList());
    var mode = (JsonObject) members.get(0);
    assertEquals(
        new JsonArray(List.of(new JsonString("one"), new JsonString("two"))),
        mode.members().get("words"));
    assertEquals(new JsonString("two"), mode.members().get("value"));
    assertEquals(
        new JsonInteger(2),
        ((JsonObject) ((JsonObject) mode.members().get("range")).members().get("start"))
            .members()
            .get("character"));

    var rows = (JsonObject) members.get(1);
    var styleWords = new JsonArray(List.of(new JsonString("plain"), new JsonString("fancy")));
    var styleDescriptor =
        new JsonObject(
            Map.of(
                "name",
                new JsonString("style"),
                "type",
                new JsonString("CHOICE"),
                "words",
                styleWords));
    var slopeDescriptor =
        new JsonObject(
            Map.of(
                "name",
                new JsonString("slope"),
                "type",
                new JsonString("NUMBER"),
                "words",
                JsonNull.NULL,
                "presence",
                new JsonString("optional")));
    var anchorDescriptor =
        new JsonObject(
            Map.of(
                "name",
                new JsonString("anchor"),
                "type",
                new JsonString("ELEMENT"),
                "words",
                JsonNull.NULL,
                "presence",
                new JsonString("optional")));
    assertEquals(
        new JsonArray(List.of(styleDescriptor, slopeDescriptor, anchorDescriptor)),
        rows.members().get("fields"));
    assertEquals(recordValues, rows.members().get("value"));

    var absent = (JsonObject) members.get(2);
    assertEquals(new JsonString("optional"), absent.members().get("presence"));
    assertEquals(JsonNull.NULL, absent.members().get("value"));
    assertEquals(JsonNull.NULL, absent.members().get("range"));
  }

  @Test
  void projectsGroupsInCodePointOrderAndRetainedValues() {
    var start = new Place.Position("site.ae", 1, 3);
    var end = new Place.Position("site.ae", 1, 4);
    var group =
        new EditorResult.Group(
            "example", "middle", Map.of("count", "INTEGER"), Set.of(), Map.of(), Map.of());
    var first = new EditorResult.Group("example", "zeta", Map.of(), Set.of(), Map.of(), Map.of());
    var last = new EditorResult.Group("example", "alpha", Map.of(), Set.of(), Map.of(), Map.of());
    var supplementary =
        new EditorResult.Group("example", "𐀀", Map.of(), Set.of(), Map.of(), Map.of());
    var bmp = new EditorResult.Group("example", "", Map.of(), Set.of(), Map.of(), Map.of());
    var metadata =
        new EditorResult.Metadata(
            List.of(), Map.of(), List.of(), List.of(first, supplementary, last, bmp, group));
    var setting =
        new EditorResult.Setting(
            "middle",
            "example",
            start,
            end,
            Map.of("count", new EditorResult.Value(new JsonInteger(3), start, end)));
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of("site.ae", 4),
            Map.of("site.ae", new Source("😀 3".getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.of(7),
            Optional.of(metadata),
            List.of(setting),
            Optional.empty());

    var result =
        SnapshotProjection.settings(
            snapshot,
            Encoding.UTF16,
            Freshness.STALE,
            new QueryParameters.Settings(Optional.empty(), false));
    var groups = (JsonArray) result.members().get("groups");
    assertEquals(
        List.of("alpha", "middle", "zeta", "", "𐀀"),
        groups.elements().stream()
            .map(value -> ((JsonString) ((JsonObject) value).members().get("group")).value())
            .toList());
    assertEquals(new JsonInteger(7), result.members().get("compile"));
    assertEquals(JsonNull.NULL, ((JsonObject) groups.elements().getFirst()).members().get("block"));
    var middle = (JsonObject) groups.elements().get(1);
    var member = (JsonObject) ((JsonArray) middle.members().get("members")).elements().getFirst();
    assertEquals(new JsonInteger(3), member.members().get("value"));
    assertEquals(
        new JsonInteger(3),
        ((JsonObject) ((JsonObject) member.members().get("range")).members().get("start"))
            .members()
            .get("character"));
    assertFalse(member.members().containsKey("effectiveValue"));
    assertFalse(member.members().containsKey("valueSource"));

    var effective =
        SnapshotProjection.settings(
            snapshot,
            Encoding.UTF16,
            Freshness.STALE,
            new QueryParameters.Settings(Optional.empty(), true));
    var effectiveGroup =
        (JsonObject) ((JsonArray) effective.members().get("groups")).elements().get(1);
    var written =
        (JsonObject) ((JsonArray) effectiveGroup.members().get("members")).elements().getFirst();
    assertEquals(new JsonInteger(3), written.members().get("effectiveValue"));
    assertEquals(new JsonString("written"), written.members().get("valueSource"));
  }

  @Test
  void projectsRetainedRangesBoxesAndRuns() {
    var start = new Place.Position("site.ae", 1, 3);
    var end = new Place.Position("site.ae", 1, 5);
    var cells =
        List.of(
            new Cell(1, -1, 3, Role.CLEAR, Optional.of("minecraft:air")),
            new Cell(0, -1, 3, Role.CLEAR, Optional.of("minecraft:air")));
    var element =
        new Element(
            "a",
            "cells",
            "kernel",
            start,
            end,
            start,
            end,
            Optional.of(new Box(0, -1, 3, 1, -1, 3)),
            Optional.of(cells));
    var source = new Source("😀 cells".getBytes(StandardCharsets.UTF_8));
    // The core joins the two cells into one run along X.
    var run = new CellRuns.Run(0, -1, 3, 2, Role.CLEAR, Optional.of("minecraft:air"));
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of("site.ae", 2),
            Map.of("site.ae", source),
            List.of(new BoundSnapshot.Entry(element, Optional.of(List.of(run)))));

    String result =
        new String(
            CanonicalJson.write(
                SnapshotProjection.elements(snapshot, Encoding.UTF16, Freshness.STALE)),
            StandardCharsets.UTF_8);
    String expected =
        "{\"elements\":[{\"box\":{\"max\":[1,-1,3],\"min\":[0,-1,3]},\"component\":\"kernel\",\"kind\":\"cells\",\"lowered\":true,\"name\":\"a\",\"path\":\"site.ae\",\"range\":{\"end\":{\"character\":5,\"line\":0},\"start\":{\"character\":3,\"line\":0}}}],\"snapshot\":\""
            + snapshot.id()
            + "\",\"stale\":true,\"versions\":{\"site.ae\":2}}";
    assertEquals(expected, result);

    String runs =
        new String(
            CanonicalJson.write(
                SnapshotProjection.cells(
                    snapshot, snapshot.elements().getFirst(), Freshness.CURRENT)),
            StandardCharsets.UTF_8);
    String expectedRuns =
        "{\"runs\":[{\"block\":\"minecraft:air\",\"length\":2,\"role\":\"clear\",\"x\":0,\"y\":-1,\"z\":3}],\"snapshot\":\""
            + snapshot.id()
            + "\",\"stale\":false,\"versions\":{\"site.ae\":2}}";
    assertEquals(expectedRuns, runs);
  }

  @Test
  void projectsPresentationOnlyOnTheDeclarationsThatCarryIt() {
    var start = new Place.Position("site.ae", 1, 3);
    var end = new Place.Position("site.ae", 1, 4);
    var types = new LinkedHashMap<String, String>();
    types.put("depth", "INTEGER");
    types.put("rows", "RECORDS");
    types.put("plain", "INTEGER");
    var rise = new EditorResult.Field("rise", "INTEGER", true, List.of());
    var depthFacts =
        new JsonObject(Map.of("default", new JsonInteger(3), "label", new JsonString("Depth")));
    var riseFacts = new JsonObject(Map.of("default", new JsonInteger(1)));
    var group =
        new JsonObject(Map.of("id", new JsonString("shape"), "label", new JsonString("Shape")));
    var presentation =
        new EditorResult.Presentation(
            Map.of(
                "depth",
                new EditorResult.MemberPresentation(depthFacts, Map.of()),
                "rows",
                new EditorResult.MemberPresentation(
                    new JsonObject(Map.of()), Map.of("rise", riseFacts))),
            List.of(group));
    var kind =
        new EditorResult.Kind(
            "example",
            "deck",
            types,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("depth", "plain"),
            Map.of(),
            Map.of("rows", List.of(rise)),
            Optional.empty(),
            Map.of(),
            presentation);
    var element =
        new Element(
            "d",
            "deck",
            "example",
            start,
            end,
            start,
            end,
            Optional.empty(),
            Optional.empty(),
            Map.of());
    var entry = new BoundSnapshot.Entry(element, Optional.empty());
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of("site.ae", 1),
            Map.of("site.ae", new Source("x y".getBytes(StandardCharsets.UTF_8))),
            List.of(entry),
            Optional.of(1),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            List.of(),
            Optional.empty());

    var result =
        SnapshotProjection.members(snapshot, entry, Encoding.UTF32, Freshness.CURRENT)
            .orElseThrow();

    var members = ((JsonArray) result.members().get("members")).elements();
    var depth = (JsonObject) members.get(0);
    assertEquals(new JsonInteger(3), depth.members().get("default"));
    assertEquals(new JsonString("Depth"), depth.members().get("label"));
    var fields = (JsonArray) ((JsonObject) members.get(1)).members().get("fields");
    var projectedRise = (JsonObject) fields.elements().getFirst();
    assertEquals(new JsonInteger(1), projectedRise.members().get("default"));
    var plain = (JsonObject) members.get(2);
    assertEquals(
        Set.of("fields", "name", "presence", "range", "type", "value", "words"),
        plain.members().keySet());
    assertEquals(new JsonArray(List.of(group)), result.members().get("groups"));
  }
}
