package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.SolvedPreflight.Slot;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.PublishedValue;
import org.assemblyengine.engine.solve.ValueEvidence;
import org.assemblyengine.engine.solve.ValueQueries;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A fresh producer with an equal projection can restore an existing reader's currency.
class PublishedValueReplayConformanceTest {
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final ValueKey LEVEL =
      new ValueKey("test.spark", new Name("level"), ValueKey.Type.INTEGER, 1);
  private static final ValueDeclarations.Publication OUTPUT =
      new ValueDeclarations.Publication(new Name("result"), LEVEL, 2);
  private static final ValueDeclarations SOURCE =
      new ValueDeclarations(List.of(OUTPUT), List.of(), List.of());
  private static final ValueDeclarations READER =
      new ValueDeclarations(List.of(), List.of(LEVEL), List.of(new Name("source")));
  private static final EditorResult.SolvedBinding BINDING = binding();

  @Test
  void distinguishesAnElementRefusalFromASingleBlockedMember() {
    var first = new Slot("b", "first");
    var second = new Slot("b", "second");
    var source = new Slot("a", "result");
    var facts =
        Map.of(
            "a", Map.of("result", SolveState.CURRENT),
            "b", Map.of("first", SolveState.CURRENT, "second", SolveState.CURRENT),
            "c", Map.of("result", SolveState.CURRENT),
            "d", Map.of("result", SolveState.CURRENT));
    var dependencies =
        Map.of(
            second,
            Set.of(source),
            new Slot("c", "result"),
            Set.of(first),
            new Slot("d", "result"),
            Set.of(second));
    var checked =
        new SolvedPreflight.Prepared(
            Map.of(), ElementData.raw(Map.of()), facts, dependencies, Set.of("a", "b"));
    var refused = Lowered.Unresolved.refused(extension("a", "source"), "refused");
    var verdict = checked.factsAfterLowering(List.of(refused));
    assertEquals(SolveState.STALE, verdict.get("a").get("result"));
    assertEquals(SolveState.CURRENT, verdict.get("b").get("first"));
    assertEquals(SolveState.STALE, verdict.get("b").get("second"));
    assertEquals(SolveState.CURRENT, verdict.get("c").get("result"));
    assertEquals(SolveState.STALE, verdict.get("d").get("result"));
    assertEquals(Set.of("b", "d"), checked.failuresAfterLowering(List.of(refused)).keySet());
  }

  @Test
  void rechecksTheExactSlotAndPreservesAnEqualReader(@TempDir Path root) throws IOException {
    var layout = world(root);
    var producer = producer(6);
    var query =
        new ValueQueries(
            BINDING, layout.scope(), "b", "test.spark", (_, _) -> Optional.of(producer));
    query.ask(query.reference(new Name("source"), 0), LEVEL, ValueQueries.Mode.REQUIRED);
    var reader =
        new ValueEvidence(
            "east.b",
            "result",
            "test.spark",
            "reader",
            "test.spark",
            READER,
            List.of(),
            query.observations());
    var saved = file("b", reader, 1);
    var original = Map.of("data/a", file("a", producer, 1), "data/b", saved);
    var equal = Map.of("data/a", file("a", producer, 2), "data/b", saved);
    var changed = Map.of("data/a", file("a", producer(7), 3), "data/b", saved);
    Engine.sharingPhysicalReplay(() -> {
      assertEquals(SolveState.CURRENT, state(layout, original, Set.of()));
      assertEquals(SolveState.STALE, state(layout, original, Set.of("data/a")));
      assertEquals(SolveState.CURRENT, state(layout, equal, Set.of()));
      assertEquals(SolveState.STALE, state(layout, changed, Set.of()));
      assertEquals(SolveState.INVALID, state(null, original, Set.of()));
      return null;
    });
  }

  /// The world declaration alone enables the new framing.
  private static WorldLayout world(Path root) throws IOException {
    Files.createDirectories(root.resolve("east"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("east/assembly.ae"),
        "assembly east { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"published_values\"],\"format\":2,\"world\":\"hall\"}");
    return WorldLayout.open(root);
  }

  private static ValueEvidence producer(long level) {
    return new ValueEvidence(
        "east.a",
        "result",
        "test.spark",
        "source",
        "test.spark",
        SOURCE,
        List.of(PublishedValue.integer(OUTPUT, level)),
        Map.of());
  }

  private static byte[] file(String owner, ValueEvidence evidence, int payload) {
    return SolvedData.write(
        SolvedContext.of(BINDING, owner, "result"), new byte[] {(byte) payload}, evidence);
  }

  /// The preflight pass receives the same local binding as planning and lowering.
  private static SolveState state(
      @Nullable WorldLayout layout, Map<String, byte[]> files, Set<String> stale) {
    var bounds = new Box(new Position(0, 0, 0), new Position(15, 15, 15));
    var site =
        new Site(
            "minecraft:overworld",
            bounds,
            List.of(),
            List.of(extension("a", "source"), extension("b", "reader")),
            List.of(),
            List.of());
    var world = SolverInputSites.world(new JsonArray(List.of()));
    return SolvedPreflight.editorFacts(site, files, BINDING, world, stale, layout)
        .get("b")
        .get("result");
  }

  private static Site.Extension extension(String name, String kind) {
    return new Site.Extension(
        name,
        AT,
        "test.spark",
        kind,
        Map.of("result", new Site.MemberValue.DataFileValue("data/" + name)),
        Map.of());
  }

  /// Each kind has the same solved slot. Only the reader names a source.
  private static EditorResult.SolvedBinding binding() {
    var declarations = List.of(kind("source", SOURCE), kind("reader", READER));
    var elements =
        List.of(
            new EditorResult.Element(
                "a",
                "source",
                "test.spark",
                AT,
                AT,
                AT,
                AT,
                Optional.empty(),
                Optional.empty(),
                Map.of()),
            new EditorResult.Element(
                "b",
                "reader",
                "test.spark",
                AT,
                AT,
                AT,
                AT,
                Optional.empty(),
                Optional.empty(),
                Map.of("source", new EditorResult.Value(new JsonString("a"), AT, AT))));
    var constraints =
        new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 15, 15, 15), Map.of());
    return new EditorResult.SolvedBinding(
        new EditorResult.Metadata(declarations, Map.of(), List.of()),
        List.of("test.spark"),
        constraints,
        elements,
        List.of());
  }

  /// The reference grants value access without a named digest.
  private static EditorResult.Kind kind(String name, ValueDeclarations values) {
    return new EditorResult.Kind(
        "test.spark",
        name,
        Map.of("source", "ELEMENT", "result", "DATA_FILE"),
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("source", "result"),
        Map.of(),
        Map.of(),
        Optional.of(Set.of("result")),
        Map.of(),
        EditorResult.Presentation.EMPTY,
        Map.of(),
        Set.of(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        values);
  }
}
