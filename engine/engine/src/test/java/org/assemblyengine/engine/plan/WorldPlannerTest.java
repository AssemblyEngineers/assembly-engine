package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pending work blocks publication but still permits inspection and source-only editor checks.
class WorldPlannerTest {
  private static final String PENDING = ".ae-world/ownership/pending.json";
  private static final String DESIGN = "bay/part.ae";
  @TempDir Path root;

  @BeforeEach
  void setup() throws IOException {
    Files.createDirectories(root.resolve("bay/data"));
    Files.createDirectories(root.resolve(".ae-world/ownership"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(
        root.resolve(DESIGN),
        "cells bay.part { box = { min = [0,0,0] "
            + "max = [0,0,0] } block = \"minecraft:stone\" }");
    Files.writeString(root.resolve("bay/data/part.bin"), "sample");
    Files.writeString(root.resolve(PENDING), "{}");
  }

  private Planner planner() throws IOException {
    return new Planner(
        WorldLayout.open(root), "test", new ComponentRegistry.Session(), new SnapshotCache());
  }

  @Test
  void capturesAndChecksTheSameWorldInputsWithPendingWork() throws IOException {
    var planner = planner();
    var buffers =
        Map.of(
            DESIGN,
            Files.readString(root.resolve(DESIGN))
                .replace("bay.part", "next")
                .getBytes(StandardCharsets.UTF_8));
    var capture = planner.capture(EditorInputs.NONE, buffers);
    var checked = planner.editor(EditorInputs.NONE, buffers);
    assertEquals(List.of(), checked.findings());
    assertEquals(capture.inputs(), checked.inputs().orElseThrow());
    assertEquals("bay.next", checked.bound().orElseThrow().elements().getFirst().name());
    assertEquals(
        List.of("bay/data/part.bin", "bay/assembly.ae", DESIGN, "world.ae", DESIGN, "world.lock"),
        capture.inputs().stream().map(EditorResult.Input::path).toList());
    assertTrue(Files.notExists(root.resolve(".ae-world/ownership/lock")));
    assertEquals("{}", Files.readString(root.resolve(PENDING)));
  }

  @Test
  void checksEditedBoundsAgainstTheSameDesignAsAReopenedWorld() throws IOException {
    var planner = planner();
    String path = "bay/assembly.ae";
    String changed = Files.readString(root.resolve(path)).replace("[0,0,0]", "[1,0,0]");
    var buffers = Map.of(path, changed.getBytes(StandardCharsets.UTF_8));
    var edited = planner.editor(EditorInputs.NONE, buffers);
    assertFalse(edited.findings().isEmpty());
    assertTrue(planner.editor(EditorInputs.NONE, Map.of()).findings().isEmpty());
    Files.writeString(root.resolve(path), changed);
    assertEquals(planner().editor(EditorInputs.NONE, Map.of()).findings(), edited.findings());
    assertEquals(edited.findings(), planner.editor(EditorInputs.NONE, Map.of()).findings());
  }

  @Test
  void refusesPublicationAfterTheAssemblyChangesDimension() throws IOException {
    Files.delete(root.resolve(PENDING));
    var planner = planner();
    var old = snapshot("minecraft:overworld");
    var registry = store(StoredKind.REGISTRY, PlanData.registry().toBytes());
    Path header = root.resolve("bay/assembly.ae");
    Files.writeString(header, Files.readString(header).replace("overworld", "the_nether"));
    List<Path> before;
    try (var paths = Files.walk(root)) {
      before = paths.sorted().toList();
    }
    Runnable fail =
        () -> {
          throw new AssertionError("Planning reached publication");
        };
    for (var result :
        List.of(planner.plan(old, registry, fail), planner.plan(old, registry, 1, fail))) {
      var refusal = (Outcome.Refused<?>) result;
      assertEquals(new Place.WholeFile("bay/assembly.ae"), refusal.findings().getFirst().place());
    }
    try (var paths = Files.walk(root)) {
      assertEquals(before, paths.sorted().toList());
    }
  }

  @Test
  void invalidHeadersCannotAuthorizeASnapshot() throws IOException {
    var engine = new Engine(WorldLayout.open(root));
    var selector = snapshot("minecraft:overworld");
    assertTrue(engine.resolveSnapshot(selector) instanceof StoredResolution.Resolved);
    Files.writeString(root.resolve("world.ae"), "world other { format = 2 language = 1 }");
    assertTrue(engine.resolveSnapshot(selector) instanceof StoredResolution.Rejected);
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.delete(root.resolve("bay/assembly.ae"));
    assertTrue(engine.resolveSnapshot(selector) instanceof StoredResolution.Rejected);
  }

  @Test
  void anOpenBufferCannotRestoreADeletedHeader() throws IOException {
    var planner = planner();
    var engine = new Engine(WorldLayout.open(root));
    var selector = snapshot("minecraft:overworld");
    var inputs = new EditorInputs(Optional.of(selector), Optional.empty());
    for (String path : List.of("world.ae", "bay/assembly.ae")) {
      Path file = root.resolve(path);
      String text = Files.readString(file);
      var buffers = Map.of(path, text.getBytes(StandardCharsets.UTF_8));
      Files.delete(file);
      var result = planner.editor(inputs, buffers);
      assertTrue(result.bound().isEmpty(), path);
      assertFalse(result.sources().containsKey(path), path);
      assertTrue(result.status().snapshot() instanceof EditorResult.Stored.Unusable, path);
      assertTrue(
          engine.resolveSnapshot(
                  selector, name -> name.equals(path) ? Optional.of(text) : Optional.empty())
              instanceof StoredResolution.Rejected,
          path);
      Files.writeString(root.resolve("world.lock"), "{}");
      assertEquals(result.status().snapshot(), planner.editor(inputs, buffers).status().snapshot());
      Files.delete(root.resolve("world.lock"));
      Files.writeString(file, text);
    }
  }

  @Test
  void selectsAgainstTheEffectiveHeaderEvenWhenTheLockIsRefused() throws IOException {
    var planner = planner();
    var old = new EditorInputs(Optional.of(snapshot("minecraft:overworld")), Optional.empty());
    var next = new EditorInputs(Optional.of(snapshot("minecraft:the_nether")), Optional.empty());
    Files.writeString(root.resolve("world.lock"), "{}");
    String path = "bay/assembly.ae";
    String changed = Files.readString(root.resolve(path)).replace("overworld", "the_nether");
    var buffers = Map.of(path, changed.getBytes(StandardCharsets.UTF_8));
    var rejected = planner.editor(old, buffers);
    assertTrue(rejected.bound().isEmpty());
    assertEquals(
        new EditorResult.Stored.Unusable(
            old.snapshot().orElseThrow().digits(), Cause.OTHER_DIMENSION),
        rejected.status().snapshot());
    assertTrue(
        planner.capture(old, buffers).inputs().stream()
            .noneMatch(i -> i.kind().equals("snapshot")));
    var accepted = planner.editor(next, buffers);
    assertTrue(accepted.bound().isEmpty());
    assertTrue(accepted.status().snapshot() instanceof EditorResult.Stored.Loaded);
    assertTrue(
        planner.capture(next, buffers).inputs().stream()
            .anyMatch(i -> i.kind().equals("snapshot")));
    Files.writeString(root.resolve(path), changed);
    assertEquals(accepted.status(), planner.editor(next, Map.of()).status());
    assertEquals(rejected.status(), planner.editor(old, Map.of()).status());
  }

  @Test
  void selectsSnapshotsAgainstTheCapturedDimensionEvenWithAWarmCache() throws IOException {
    var planner = planner();
    var registry = Optional.of(store(StoredKind.REGISTRY, PlanData.registry().toBytes()));
    var old = new EditorInputs(Optional.of(snapshot("minecraft:overworld")), registry);
    var next = new EditorInputs(Optional.of(snapshot("minecraft:the_nether")), registry);
    assertTrue(
        planner.editor(old, Map.of()).status().snapshot() instanceof EditorResult.Stored.Loaded);
    String path = "bay/assembly.ae";
    String changed = Files.readString(root.resolve(path)).replace("overworld", "the_nether");
    var buffers = Map.of(path, changed.getBytes(StandardCharsets.UTF_8));
    var wrong = planner.editor(old, buffers);
    assertEquals(
        new EditorResult.Stored.Unusable(
            old.snapshot().orElseThrow().digits(), Cause.OTHER_DIMENSION),
        wrong.status().snapshot());
    assertTrue(wrong.bound().orElseThrow().elements().getFirst().cells().isEmpty());
    assertEquals(planner.capture(old, buffers).inputs(), wrong.inputs().orElseThrow());
    var edited = planner.editor(next, buffers);
    assertEquals(planner.capture(next, buffers).inputs(), edited.inputs().orElseThrow());
    assertEquals(
        1, edited.bound().orElseThrow().elements().getFirst().cells().orElseThrow().size());
    var constraints =
        edited.bound().orElseThrow().authoring().orElseThrow().constraints().orElseThrow();
    assertTrue(Engine.validCapturedConstraints(edited.sources(), constraints));
    Files.writeString(root.resolve(path), changed);
    var reopened = planner().editor(next, Map.of());
    assertEquals(reopened.status(), edited.status());
    assertEquals(reopened.findings(), edited.findings());
    assertEquals(reopened.status(), planner.editor(next, Map.of()).status());
    assertEquals(wrong.status(), planner.editor(old, Map.of()).status());
  }

  /// Keep the world contents constant across the two dimensions.
  private DigestPrefix snapshot(String dimension) throws IOException {
    var snapshot =
        new Snapshot(
            dimension,
            1728000,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    return store(StoredKind.SNAPSHOT, snapshot.toBytes());
  }

  /// Install a stored input under the digest the selector will resolve.
  private DigestPrefix store(StoredKind kind, byte[] bytes) throws IOException {
    var directory = Files.createDirectories(root.resolve(kind.directory(WorldLayout.open(root))));
    String digest = StoreReader.digest(bytes);
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  @Test
  void editorProjectsLocalCellsAndValidatesCapturedAssemblyWithoutRereadingDisk()
      throws IOException {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    for (String kind : List.of("snapshots", "registry")) {
      Path target = Files.createDirectory(root.resolve(".ae-world").resolve(kind));
      try (var entries = Files.list(fixture.resolve(".ae").resolve(kind))) {
        Path file = entries.toList().getFirst();
        Files.copy(file, target.resolve(file.getFileName()));
      }
    }
    Files.writeString(
        root.resolve("bay/guard.ae"),
        "protection guard { box = { min = [0,0,0] max = [0,0,0] } allows = [bay.part] }");
    var result = planner().editor(new DigestPrefix("bda553"), new DigestPrefix("0fd2c7"), Map.of());
    var bound = result.bound().orElseThrow();
    var element = bound.elements().getFirst();
    assertEquals("bay.part", element.name());
    assertEquals(1, element.cells().orElseThrow().size());
    var design = bound.design().orElseThrow();
    var recipe = design.recipe().orElseThrow();
    var restored = Engine.decodeDesignRecipe(Engine.encodeDesignRecipe(recipe));
    var owner =
        (org.assemblyengine.engine.editor.DesignCells.Owned) restored.get().runs().getFirst();
    assertEquals("bay.part", owner.owner());
    Files.writeString(
        root.resolve("bay/other.ae"),
        "cells other { box = { min = [0,0,0] max = [0,0,0] } block = \"minecraft:dirt\" }");
    var conflicted =
        planner().editor(new DigestPrefix("bda553"), new DigestPrefix("0fd2c7"), Map.of());
    var captured = conflicted.bound().orElseThrow().recipe().orElseThrow();
    var decoded = Engine.decodeDesignRecipe(Engine.encodeDesignRecipe(captured));
    var conflict =
        (org.assemblyengine.engine.editor.DesignCells.Conflict) decoded.get().runs().getFirst();
    assertEquals(List.of("bay.other", "bay.part"), conflict.elements());
    var constraints = bound.authoring().orElseThrow().constraints().orElseThrow();
    Files.delete(root.resolve("bay/assembly.ae"));
    assertTrue(Engine.validCapturedConstraints(result.sources(), constraints));
    assertEquals("minecraft:overworld", Engine.capturedDimension(result.sources()));
    assertEquals("{}", Files.readString(root.resolve(PENDING)));
    assertFalse(Files.exists(root.resolve(".ae")));
  }

  @Test
  void followsLocalAndQualifiedReferencesToOneVisibleDeclaration() throws IOException {
    String design = "protection guard { box = { min = [0,0,0] max = [0,0,0] } allows = [part] }";
    Files.writeString(root.resolve("bay/guard.ae"), design);
    var engine = new Engine(WorldLayout.open(root));
    var result = engine.compileForEditor(EditorInputs.NONE, Map.of());
    assertEquals("bay.part", engine.editorSymbols(result, DESIGN).getFirst().name());
    assertEquals(1, engine.editorDefinition(result, "bay/guard.ae", design.indexOf("part")).size());
    assertEquals(
        List.of(
            new EditorQuery.Range(
                "bay/guard.ae", design.indexOf("part"), design.indexOf("part") + 4)),
        engine.editorReferences(result, DESIGN, "cells ".length(), EditorQuery.Declaration.OMIT));
    assertTrue(engine.editorFormat(result, DESIGN).orElseThrow().contains("bay.part"));
    assertTrue(engine.editorSymbols(result, "world.ae").isEmpty());
    assertTrue(engine.editorSymbols(result, "bay/assembly.ae").isEmpty());
  }

  @Test
  void capturesOpenKitsAtTheirVisiblePathsAndRefusesForeignBuffers() throws IOException {
    var buffers =
        Map.of(
            "bay/data/part.aekit", "broken".getBytes(StandardCharsets.UTF_8),
            "data/part.aekit", "unrelated".getBytes(StandardCharsets.UTF_8),
            "bay/data/solved/part.aekit", "reserved".getBytes(StandardCharsets.UTF_8));
    var planner = planner();
    var result = planner.editor(EditorInputs.NONE, buffers);
    var capture = planner.capture(EditorInputs.NONE, buffers);
    assertEquals(java.util.Set.of("bay/data/part.aekit"), result.kits().keySet());
    assertEquals(
        "broken",
        new String(result.kits().get("bay/data/part.aekit").bytes(), StandardCharsets.UTF_8));
    assertTrue(!result.kitFindings().isEmpty());
    assertEquals(capture.inputs(), result.inputs().orElseThrow());
  }

  @Test
  void editorAndWatcherUseTheVisiblePathsOfTheSelectedAssembly() throws IOException {
    var engine = new Engine(WorldLayout.open(root));
    assertEquals(
        "bay.part",
        engine
            .compileForEditor(EditorInputs.NONE, Map.of())
            .bound()
            .orElseThrow()
            .elements()
            .getFirst()
            .name());
    for (String path : List.of("world.ae", "bay/assembly.ae", DESIGN, "bay/sub/new.ae")) {
      assertEquals(path, engine.editorDocumentPath(root.resolve(path)).orElseThrow());
    }
    for (String path :
        List.of(
            "site.ae",
            "other.ae",
            "bay/data/other.ae",
            "bay/.hidden/p.ae",
            "bay/../world.ae",
            ".ae-world/undo.pack")) {
      assertTrue(engine.editorDocumentPath(root.resolve(path)).isEmpty(), path);
    }
    for (String path : List.of("world.lock", "bay/data/part.bin", "bay/data/solved/part.shape")) {
      assertEquals(path, engine.editorWatchedPath(root.resolve(path)).orElseThrow().path());
    }
    assertTrue(engine.editorWatchedPath(root.resolve("ae.lock")).isEmpty());
    var path = ".ae-world/bindings/bay.json";
    assertEquals(path, engine.editorWatchedPath(root.resolve(path)).orElseThrow().path());
    assertTrue(engine.editorWatchedPath(root.resolve(".ae-world/bindings/other.json")).isEmpty());
    assertTrue(engine.editorWatchedPath(root.resolve("data/part.bin")).isEmpty());
    assertEquals(
        "bay/data/part.aekit",
        engine.editorKitPath(root.resolve("bay/data/part.aekit")).orElseThrow());
  }

  @Test
  void refusesBothPlanFormsBeforeSelectingStoredInputs() throws IOException {
    var planner = planner();
    var prefix = new DigestPrefix("ab");
    for (var outcome : List.of(planner.plan(prefix, prefix), planner.plan(prefix, prefix, 1))) {
      var failure = ((Outcome.Refused<?>) outcome).findings().getFirst();
      assertEquals(Cause.PENDING, failure.cause());
      assertEquals(new Place.WholeFile(PENDING), failure.place());
      assertTrue(failure.message().contains("ae world settle"));
    }
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
    assertFalse(Files.exists(root.resolve(".ae")));
    assertEquals("{}", Files.readString(root.resolve(PENDING)));
  }
}
