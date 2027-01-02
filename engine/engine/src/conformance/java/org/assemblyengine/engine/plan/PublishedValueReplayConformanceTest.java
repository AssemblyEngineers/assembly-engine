package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.WorldView;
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
    world(root, "[\"published_values\"]");
    var layout = WorldLayout.open(root);
    var producer = producer(layout, 6);
    var saved = reader(layout, producer);
    var original = Map.of("data/a", file("a", producer, 1), "data/b", saved);
    var equal = Map.of("data/a", file("a", producer, 2), "data/b", saved);
    var changed = Map.of("data/a", file("a", producer(layout, 7), 3), "data/b", saved);
    Engine.sharingPhysicalReplay(() -> {
      assertEquals(SolveState.CURRENT, state(layout, original, Set.of()));
      assertEquals(SolveState.STALE, state(layout, original, Set.of("data/a")));
      assertEquals(SolveState.CURRENT, state(layout, equal, Set.of()));
      assertEquals(SolveState.STALE, state(layout, changed, Set.of()));
      assertEquals(SolveState.INVALID, state(null, original, Set.of()));
      return null;
    });
  }

  /// Identical local names, paths and projections never grant authority across assemblies.
  @Test
  void keepsValueReadsLocalWithSharedClaims(@TempDir Path root) throws IOException {
    world(root, "[\"published_values\",\"shared_claims\"]");
    assembly(root, "west");
    var east = OpenedWorld.readAssembly(root, "east");
    var west = OpenedWorld.readAssembly(root, "west");
    var query =
        new ValueQueries(
            BINDING,
            east.scope(),
            "b",
            "test.spark",
            (_, _) -> {
              throw new AssertionError("A foreign source must fail before lookup");
            });
    var source = query.reference(new Name("source"), 0);
    var foreign = new ValueQueries.Source(source.origin(), west.scope().qualify("a"));
    assertThrows(
        IllegalArgumentException.class,
        () -> query.ask(foreign, LEVEL, ValueQueries.Mode.REQUIRED));

    var local = producer(east, 6);
    var sibling = producer(west, 6);
    var saved = reader(east, local);
    var files = Map.of("data/a", file("a", local, 1), "data/b", saved);
    var westFiles = Map.of("data/a", file("a", sibling, 1), "data/b", reader(west, sibling));
    var transplanted = Map.of("data/a", westFiles.get("data/a"), "data/b", saved);
    Engine.sharingPhysicalReplay(() -> {
      assertEquals(SolveState.CURRENT, state(east, files, Set.of()));
      assertEquals(SolveState.STALE, state(east, transplanted, Set.of()));
      assertEquals(SolveState.STALE, state(east, files, Set.of("data/a")));
      assertEquals(SolveState.STALE, state(west, transplanted, Set.of()));
      assertEquals(SolveState.CURRENT, state(west, westFiles, Set.of()));
      return null;
    });
  }

  private static byte[] reader(WorldView layout, ValueEvidence producer) {
    var query =
        new ValueQueries(
            BINDING,
            layout.scope(),
            "b",
            "test.spark",
            (name, member) -> {
              assertEquals(layout.scope().qualify(name), producer.element());
              assertEquals(producer.member(), member);
              return Optional.of(producer);
            });
    var source = query.reference(new Name("source"), 0);
    var value = query.ask(source, LEVEL, ValueQueries.Mode.REQUIRED).orElseThrow();
    assertEquals(producer.publication(LEVEL).value(), value.value());
    var reader =
        new ValueEvidence(
            layout.scope().qualify("b"),
            "result",
            "test.spark",
            "reader",
            "test.spark",
            READER,
            List.of(),
            query.observations());
    assertEquals(
        List.of(
            new JsonArray(
                List.of(new JsonString(producer.element()), new JsonString(producer.member())))),
        reader.sources());
    return file("b", reader, 1);
  }

  /// The world declaration alone enables the new framing.
  private static void world(Path root, String features) throws IOException {
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":" + features + ",\"format\":2,\"world\":\"hall\"}");
    assembly(root, "east");
  }

  private static void assembly(Path root, String name) throws IOException {
    Files.createDirectories(root.resolve(name));
    Files.writeString(
        root.resolve(name).resolve("assembly.ae"),
        "assembly "
            + name
            + " { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
  }

  private static ValueEvidence producer(WorldView layout, long level) {
    return new ValueEvidence(
        layout.scope().qualify("a"),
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
      @Nullable WorldView layout, Map<String, byte[]> files, Set<String> stale) {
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
        Map.of(),
        values);
  }
}
