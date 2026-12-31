package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Box;
import org.assemblyengine.engine.editor.EditorResult.Cell;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Role;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.lsp.SnapshotProjection.Freshness;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CellRuns;
import org.junit.jupiter.api.Test;

/// Tests the wire shape of retained elements and precomposition cell runs.
class SnapshotProjectionTest {
  /// Pairs a declaration with its expected retained value in declaration order.
  private record RetainedMember(String name, String type, JsonValue value) {}

  @Test
  void includesParentFieldsAndClosingBraceAfterTheLastChildInTheListRange() {
    String source = "sequence dawn { pulse high { pulse echo { beats = 2 } beats = 4 } }";
    var members =
        projectMembers(
            sequenceKind(),
            new BoundSnapshot.Entry(sequence(source), Optional.empty()),
            source,
            Map.of("design.ae", 1),
            1);
    var range = (JsonObject) members.getFirst().get("range");
    var end = (JsonObject) range.members().get("end");
    assertEquals(new JsonInteger(source.lastIndexOf('}') - 1), end.members().get("character"));
  }

  private static Element sequence(String source) {
    var pulse = new Name("pulse");
    var word =
        new NestedBlock(
            new Name("sequence"),
            new Name("steps"),
            pulse,
            new Name("key"),
            true,
            Map.of(pulse, new Name("parent")));
    var scope = new Name("tempo");
    var fields =
        List.of(
            new Kinds.Field(
                "key",
                Kinds.Type.NAME,
                false,
                List.of(),
                Member.definesName(new Name("key"), scope).names()),
            new Kinds.Field(
                "parent",
                Kinds.Type.NAME,
                true,
                List.of(),
                Member.refersToName(new Name("parent"), scope).names()),
            new Kinds.Field("beats", Kinds.Type.INTEGER, List.of()));
    var steps = new Kinds.Declared(Kinds.Type.RECORDS, false, List.of(), fields, false);
    var kinds =
        new Kinds(
            Map.of("example.pulses", Map.of("sequence", Map.of("steps", steps))),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of("example.pulses", List.of(word)));
    String site =
        "site sample { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.pulses\"] }";
    var inspection =
        SiteCheck.inspect(
            Map.of(
                "site.ae",
                site.getBytes(StandardCharsets.UTF_8),
                "design.ae",
                source.getBytes(StandardCharsets.UTF_8)),
            kinds,
            _ -> false);
    var bound = inspection.elements().orElseThrow().getFirst();
    return new Element(
        bound.name(),
        bound.kind(),
        bound.component(),
        bound.start(),
        bound.end(),
        bound.nameStart(),
        bound.nameEnd(),
        Optional.empty(),
        Optional.empty(),
        bound.members());
  }

  private static EditorResult.Kind sequenceKind() {
    return new EditorResult.Kind(
        "example.pulses",
        "sequence",
        Map.of("steps", "RECORDS"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of(),
        Map.of(),
        Map.of(
            "steps",
            List.of(
                new EditorResult.Field("key", "NAME", List.of()),
                new EditorResult.Field("parent", "NAME", true, List.of()),
                new EditorResult.Field("beats", "INTEGER", List.of()))));
  }

  @Test
  void projectsEveryRetainedValueTypeAndPartMembers() {
    var start = new Place.Position("site.ae", 1, 1);
    var end = new Place.Position("site.ae", 1, 2);
    var coordinates =
        new JsonArray(List.of(new JsonInteger(1), new JsonInteger(2), new JsonInteger(3)));
    var expected =
        List.of(
            new RetainedMember("integer", "INTEGER", new JsonInteger(5)),
            new RetainedMember("number", "NUMBER", new JsonString("1/2")),
            new RetainedMember("resource", "RESOURCE_ID", new JsonString("minecraft:stone")),
            new RetainedMember("element", "ELEMENT", new JsonString("host")),
            new RetainedMember("file", "DATA_FILE", new JsonString("data.txt")),
            new RetainedMember(
                "box", "BOX", new JsonObject(Map.of("min", coordinates, "max", coordinates))),
            new RetainedMember("positions", "POSITIONS", new JsonArray(List.of(coordinates))),
            new RetainedMember(
                "elements", "ELEMENTS", new JsonArray(List.of(new JsonString("host")))),
            new RetainedMember("on", "ELEMENT", new JsonString("host")),
            new RetainedMember("slot", "SLOT", new JsonString("top")));
    var types = new LinkedHashMap<String, String>();
    var values = new LinkedHashMap<String, JsonValue>();
    for (RetainedMember member : expected) {
      types.put(member.name(), member.type());
      values.put(member.name(), member.value());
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

    var entry = retainedEntry(kind, "p", start, end, values);
    var members = projectMembers(kind, entry, "x", Map.of(), 1);

    assertEquals(
        expected,
        members.stream()
            .map(member ->
                new RetainedMember(
                    ((JsonString) member.get("name")).value(),
                    ((JsonString) member.get("type")).value(),
                    member.get("value")))
            .toList());
  }

  @Test
  void projectsDeclaredMembersInOrderWithFieldsChoicesAndAbsentValues() {
    var start = new Place.Position("site.ae", 1, 3);
    var end = new Place.Position("site.ae", 1, 4);
    var kind = deckKind();
    var recordValues =
        new JsonArray(
            List.of(
                new JsonObject(
                    Map.of(
                        "style", new JsonString("plain"),
                        "slope", new JsonString("1/3"),
                        "anchor", new JsonString("north-pier"))),
                new JsonObject(Map.of("style", new JsonString("fancy")))));
    var entry =
        retainedEntry(
            kind, "d", start, end, Map.of("mode", new JsonString("two"), "rows", recordValues));

    var members = projectMembers(kind, entry, "😀 x", Map.of("site.ae", 4), 7);

    assertEquals(
        List.of(new JsonString("mode"), new JsonString("rows"), new JsonString("count")),
        members.stream().map(member -> member.get("name")).toList());
    var mode = members.get(0);
    assertEquals(
        new JsonArray(List.of(new JsonString("one"), new JsonString("two"))), mode.get("words"));
    assertEquals(new JsonString("two"), mode.get("value"));
    assertEquals(
        new JsonInteger(2),
        ((JsonObject) ((JsonObject) mode.get("range")).members().get("start"))
            .members()
            .get("character"));

    var rows = members.get(1);
    assertEquals(deckFieldDescriptors(), rows.get("fields"));
    assertEquals(recordValues, rows.get("value"));

    var absent = members.get(2);
    assertEquals(new JsonString("optional"), absent.get("presence"));
    assertEquals(JsonNull.NULL, absent.get("value"));
    assertEquals(JsonNull.NULL, absent.get("range"));
  }

  private static EditorResult.Kind deckKind() {
    var types = new LinkedHashMap<String, String>();
    types.put("mode", "CHOICE");
    types.put("rows", "RECORDS");
    types.put("count", "INTEGER");
    var style = new EditorResult.Field("style", "CHOICE", List.of("plain", "fancy"));
    var slope = new EditorResult.Field("slope", "NUMBER", true, List.of());
    var anchor = new EditorResult.Field("anchor", "ELEMENT", true, List.of());
    return new EditorResult.Kind(
        "example",
        "deck",
        types,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("count"),
        Map.of("mode", List.of("one", "two")),
        Map.of("rows", List.of(style, slope, anchor)));
  }

  private static BoundSnapshot.Entry retainedEntry(
      EditorResult.Kind kind,
      String name,
      Place.Position start,
      Place.Position end,
      Map<String, JsonValue> values) {
    var authored = new LinkedHashMap<String, EditorResult.Value>();
    values.forEach(
        (member, value) -> authored.put(member, new EditorResult.Value(value, start, end)));
    return new BoundSnapshot.Entry(
        new Element(
            name,
            kind.name(),
            kind.component(),
            start,
            end,
            start,
            end,
            Optional.empty(),
            Optional.empty(),
            authored),
        Optional.empty());
  }

  private static List<Map<String, JsonValue>> projectMembers(
      EditorResult.Kind kind,
      BoundSnapshot.Entry entry,
      String source,
      Map<String, Integer> versions,
      int compile) {
    var snapshot =
        new BoundSnapshot(
            "retained",
            versions,
            Map.of(
                entry.element().start().path(),
                new Source(source.getBytes(StandardCharsets.UTF_8))),
            List.of(entry),
            Optional.of(compile),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            List.of(),
            Optional.empty());

    var result =
        SnapshotProjection.members(snapshot, entry, Encoding.UTF32, Freshness.CURRENT)
            .orElseThrow();
    return ((JsonArray) result.members().get("members"))
        .elements().stream().map(JsonObject.class::cast).map(JsonObject::members).toList();
  }

  private static JsonArray deckFieldDescriptors() {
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
    return new JsonArray(List.of(styleDescriptor, slopeDescriptor, anchorDescriptor));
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
            new QueryParameters.Settings(Optional.empty(), false, false));
    var groups = (JsonArray) result.get("groups");
    assertEquals(
        List.of("alpha", "middle", "zeta", "", "𐀀"),
        groups.elements().stream()
            .map(value -> ((JsonString) ((JsonObject) value).members().get("group")).value())
            .toList());
    assertEquals(new JsonInteger(7), result.get("compile"));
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
            new QueryParameters.Settings(Optional.empty(), true, false));
    var effectiveGroup = (JsonObject) ((JsonArray) effective.get("groups")).elements().get(1);
    var written =
        (JsonObject) ((JsonArray) effectiveGroup.members().get("members")).elements().getFirst();
    assertEquals(new JsonInteger(3), written.members().get("effectiveValue"));
    assertEquals(new JsonString("written"), written.members().get("valueSource"));
  }

  @Test
  void projectsWhichElementsTakeCellsAndOmitsTheKeysWhenNoneDo() {
    var start = new Place.Position("site.ae", 1, 3);
    var end = new Place.Position("site.ae", 1, 5);
    var element =
        new Element(
            "wall",
            "cells",
            "kernel",
            start,
            end,
            start,
            end,
            Optional.of(new Box(0, 0, 0, 5, 0, 0)),
            Optional.empty());
    var stone = Optional.of("minecraft:stone");
    var runs =
        List.of(
            new CellRuns.Run(0, 0, 0, 1, Role.WRITE, stone, Optional.empty()),
            new CellRuns.Run(1, 0, 0, 2, Role.WRITE, stone, Optional.of("gate")),
            new CellRuns.Run(3, 0, 0, 1, Role.WRITE, stone, Optional.empty()),
            new CellRuns.Run(4, 0, 0, 1, Role.WRITE, stone, Optional.of("arch")),
            new CellRuns.Run(5, 0, 0, 1, Role.WRITE, stone, Optional.of("gate")));
    var source = new Source("cells wall {}".getBytes(StandardCharsets.UTF_8));
    BoundSnapshot withLosses =
        new BoundSnapshot(
            "retained",
            Map.of("site.ae", 2),
            Map.of("site.ae", source),
            List.of(new BoundSnapshot.Entry(element, Optional.of(runs))));
    BoundSnapshot withoutLosses =
        new BoundSnapshot(
            "retained",
            Map.of("site.ae", 2),
            Map.of("site.ae", source),
            List.of(new BoundSnapshot.Entry(element, Optional.of(List.of(runs.getFirst())))));

    String elements =
        new String(
            CanonicalJson.write(
                SnapshotProjection.elements(withLosses, Encoding.UTF16, Freshness.CURRENT)),
            StandardCharsets.UTF_8);
    String plain =
        new String(
            CanonicalJson.write(
                SnapshotProjection.elements(withoutLosses, Encoding.UTF16, Freshness.CURRENT)),
            StandardCharsets.UTF_8);
    String cells =
        new String(
            CanonicalJson.write(
                SnapshotProjection.cells(
                    withLosses, withLosses.elements().getFirst(), Freshness.CURRENT)),
            StandardCharsets.UTF_8);

    assertTrue(
        elements.contains(
            "\"taken\":[{\"by\":\"arch\",\"cells\":1},{\"by\":\"gate\",\"cells\":3}]"),
        elements);
    assertFalse(plain.contains("taken"), plain);
    assertTrue(cells.contains("\"takenBy\":\"gate\""), cells);
    assertEquals(2, cells.split("\"takenBy\":\"gate\"", -1).length - 1);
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
