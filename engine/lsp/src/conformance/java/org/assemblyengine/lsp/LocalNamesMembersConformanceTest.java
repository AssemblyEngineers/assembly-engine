package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.LocalNames;
import org.assemblyengine.engine.editor.EditorResult.NameUse;
import org.assemblyengine.lsp.SnapshotProjection.Freshness;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.BoundSnapshot;
import org.junit.jupiter.api.Test;

/// Holds the descriptors `ae/workspace/members` gives a structure type's names to the
/// `members.json` of the local names fixtures. The kind is the one `base/kinds.txt` declares, as
/// the editor captures it, and each value is the fixture's own: the engine's cases hold binding to
/// those values.
class LocalNamesMembersConformanceTest {
  private static final Path READS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "local-names", "reads");

  @Test
  void describesEachNameWithItsScopeAndUse() throws IOException {
    ReadResult read = CanonicalJson.readValue(Files.readAllBytes(READS.resolve("members.json")));
    var expected =
        (JsonObject) assertInstanceOf(ReadResult.Accepted.class, read, read.toString()).value();

    Map<String, JsonValue> described = describe(expected);

    expected
        .members()
        .forEach((name, descriptor) -> assertEquals(descriptor, described.get(name), name));
  }

  /// The descriptors of `ae/workspace/members` by member name, without their ranges.
  private static Map<String, JsonValue> describe(JsonObject expected) throws IOException {
    var start = new Place.Position("design.ae", 1, 1);
    var values = new LinkedHashMap<String, EditorResult.Value>();
    var guides = (JsonObject) expected.members().get("guides");
    values.put("guides", new EditorResult.Value(guides.members().get("value"), start, start));
    var element =
        new EditorResult.Element(
            "arch",
            "structure_type",
            "fixture",
            start,
            start,
            start,
            start,
            Optional.empty(),
            Optional.empty(),
            values);
    var entry = new BoundSnapshot.Entry(element, Optional.empty());
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of(),
            Map.of(
                "design.ae",
                new EditorResult.Source(
                    "structure_type arch {}\n".getBytes(StandardCharsets.UTF_8))),
            List.of(entry),
            Optional.of(1),
            Optional.of(new EditorResult.Metadata(List.of(kind()), Map.of(), List.of())),
            List.of(),
            Optional.empty());

    var reply =
        SnapshotProjection.members(snapshot, entry, Encoding.UTF32, Freshness.CURRENT)
            .orElseThrow();
    var described = new LinkedHashMap<String, JsonValue>();
    for (JsonValue item : ((JsonArray) reply.members().get("members")).elements()) {
      var descriptor = new LinkedHashMap<>(((JsonObject) item).members());
      descriptor.remove("range");
      described.put(((JsonString) descriptor.get("name")).value(), new JsonObject(descriptor));
    }
    return described;
  }

  /// The members of `base/kinds.txt` that the case describes.
  private static EditorResult.Kind kind() {
    var types = new LinkedHashMap<String, String>();
    types.put("main", "NAME");
    types.put("guides", "RECORDS");
    var guides =
        List.of(
            field("name", "NAME", true, new LocalNames("guide", NameUse.DEFINES)),
            new EditorResult.Field("rise", "INTEGER", List.of()),
            field("part", "NAME", false, new LocalNames("role", NameUse.OPEN)));
    return new EditorResult.Kind(
        "fixture",
        "structure_type",
        types,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("main"),
        Map.of(),
        Map.of("guides", guides),
        Optional.empty(),
        Map.of(),
        EditorResult.Presentation.EMPTY,
        Map.of("main", new LocalNames("guide", NameUse.REFERS)));
  }

  private static EditorResult.Field field(
      String name, String type, boolean optional, LocalNames names) {
    return new EditorResult.Field(name, type, optional, List.of(), Optional.of(names));
  }
}
