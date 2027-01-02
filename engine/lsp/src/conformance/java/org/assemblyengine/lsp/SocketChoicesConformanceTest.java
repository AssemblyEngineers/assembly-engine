package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.workspace.BoundSnapshot;
import org.junit.jupiter.api.Test;

/// The workspace replies keep the plain word array, including for an empty socket.
class SocketChoicesConformanceTest {
  @Test
  void emptyAndPopulatedFieldsKeepTheirSourceAndOrderedOffers() throws IOException {
    check("empty", Map.of());
    check("offered", Map.of(new Name("a_1"), "sample.first", new Name("a2"), "sample.second"));
  }

  private static void check(String fixture, Map<Name, String> providers) throws IOException {
    var file = Path.of(System.getProperty("assembly.fixtureRoot"), "socket-choices", fixture + ".json");
    var expected = assertInstanceOf(ReadResult.Accepted.class,
        CanonicalJson.readValue(Files.readAllBytes(file))).value();
    var socket = new SocketFacts("sample.music", new Name("tone"), providers);
    var facts = new JsonObject(Map.of("socket", socket.wire()));
    var presentation = new EditorResult.Presentation(
        Map.of("tone", new EditorResult.MemberPresentation(facts, Map.of())), List.of());
    var kind = new EditorResult.Kind(
        "sample.notes", "note", Map.of("tone", "CHOICE"), List.of(), List.of(),
        Optional.empty(), Set.of(), Map.of("tone", socket.words()), Map.of(),
        Optional.empty(), Map.of(), presentation, Map.of());
    var at = new Place.Position("design.ae", 1, 1);
    var element = new EditorResult.Element("one", "note", "sample.notes", at, at, at, at,
        Optional.empty(), Optional.empty(), Map.of());
    var entry = new BoundSnapshot.Entry(element, Optional.empty());
    var source = new EditorResult.Source("note one {}\n".getBytes(StandardCharsets.UTF_8));
    var snapshot = new BoundSnapshot("retained", Map.of(), Map.of("design.ae", source),
        List.of(entry), Optional.of(1),
        Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
        List.of(), Optional.empty());
    var reply = SnapshotProjection.members(snapshot, entry, SourcePositions.Encoding.UTF32,
        SnapshotProjection.Freshness.CURRENT).orElseThrow();
    var members = (JsonArray) reply.members().get("members");
    assertEquals(List.of(expected), members.elements());
  }
}
