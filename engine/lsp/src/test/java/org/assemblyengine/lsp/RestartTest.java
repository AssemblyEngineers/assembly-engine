package org.assemblyengine.lsp;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.DesignCells;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CellRuns;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What a compile process reports for the next one to start from comes back from the front's seed
/// as it was: the buffers, the context, the retained snapshot with its sources, elements and runs,
/// and the identity, paths and number the front adds.
class RestartTest {
  @TempDir Path site;

  @Test
  void availabilitySurvivesRealSeedRoundTrip() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    Files.copy(fixture.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(fixture.resolve("floor.ae"), site.resolve("floor.ae"));
    Files.writeString(
        site.resolve("protection.ae"),
        "protection well { box = { min = [0, 0, 0] max = [15, 0, 15] } }\n");
    copyStoredInputs(fixture);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    try {
      BoundSnapshot captured;
      try (var workspace =
          new Workspace(
              site,
              EditorContext.start(EditorWorkspaceTest.BOTH),
              new Workspace.Threads(timer, workers),
              _ -> {})) {
        workspace.start();
        captured = workspace.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow();
      }
      var recipe = assertInstanceOf(BoundSnapshot.Ready.class, captured.availability()).recipe();
      byte[] recipeBytes = Engine.encodeDesignRecipe(recipe);
      var original = recipe.design();
      assertFalse(original.isWorkedOut());
      var encoded = piped(Restart.snapshot(captured));
      assertFalse(original.isWorkedOut());
      Files.delete(site.resolve("floor.ae"));
      Files.delete(site.resolve("protection.ae"));
      try (var empty =
          new Workspace(
              site,
              EditorContext.start(EditorWorkspaceTest.BOTH),
              new Workspace.Threads(timer, workers),
              _ -> {})) {
        empty.start();
        var emptySnapshot = empty.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow();
        var emptyBack =
            Restart.read(piped(seed(Map.of("retained", Restart.snapshot(emptySnapshot)))))
                .orElseThrow()
                .seed()
                .retained()
                .orElseThrow();
        assertEquals(
            DesignCells.NONE,
            assertInstanceOf(BoundSnapshot.Ready.class, emptyBack.availability())
                .recipe()
                .design()
                .get());
      }
      Files.delete(site.resolve("site.ae"));
      var back =
          Restart.read(piped(seed(Map.of("retained", encoded))))
              .orElseThrow()
              .seed()
              .retained()
              .orElseThrow();
      assertEquals(captured.id(), back.id());
      assertEquals(captured.compile(), back.compile());
      var restored =
          assertInstanceOf(BoundSnapshot.Ready.class, back.availability()).recipe().design();
      assertFalse(restored.isWorkedOut());
      assertArrayEquals(
          recipeBytes,
          Engine.encodeDesignRecipe(
              assertInstanceOf(BoundSnapshot.Ready.class, back.availability()).recipe()));
      var outer = (JsonObject) encoded;
      var design = (JsonObject) outer.members().get("design");
      var payload = (JsonString) design.members().get("recipe");
      System.out.println(
          "recipe="
              + recipeBytes.length
              + " base64="
              + payload.value().length()
              + " checkpoint="
              + CanonicalJson.write(encoded).length
              + " seed="
              + CanonicalJson.write(seed(Map.of("retained", encoded))).length);
      var future =
          new TreeMap<>(
              ((JsonObject) ((ReadResult.Accepted) CanonicalJson.read(recipeBytes)).value())
                  .members());
      future.put("version", new JsonInteger(2));
      var bad = new TreeMap<>(outer.members());
      bad.put(
          "design",
          new JsonObject(
              Map.of(
                  "tag",
                  new JsonString("ready"),
                  "recipe",
                  new JsonString(
                      java.util.Base64.getEncoder()
                          .encodeToString(CanonicalJson.write(new JsonObject(future)))))));
      assertThrows(
          EngineFault.class, () -> Restart.read(seed(Map.of("retained", new JsonObject(bad)))));
      var expected = new java.util.ArrayList<DesignCells.Run>();
      for (int z = 0; z < 16; z++) {
        expected.add(
            new DesignCells.Owned(
                0,
                0,
                z,
                16,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "floor",
                true,
                false));
      }
      assertEquals(new DesignCells(expected), restored.get());
      assertSame(restored.get(), restored.get());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private void copyStoredInputs(Path fixture) throws Exception {
    for (String path :
        List.of(
            ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json",
            ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json")) {
      Files.createDirectories(site.resolve(path).getParent());
      Files.copy(fixture.resolve(path), site.resolve(path));
    }
  }

  @Test
  void legacyAndUnloweredRemainDistinct() {
    var old = snapshot();
    var unlowered =
        new BoundSnapshot(
            old.id(),
            old.versions(),
            old.sources(),
            old.elements(),
            old.compile(),
            old.metadata(),
            old.settings(),
            old.inputs(),
            new BoundSnapshot.Unlowered());
    var legacyBack =
        Restart.read(seed(Map.of("retained", piped(Restart.snapshot(old)))))
            .orElseThrow()
            .seed()
            .retained()
            .orElseThrow();
    var unloweredBack =
        Restart.read(seed(Map.of("retained", piped(Restart.snapshot(unlowered)))))
            .orElseThrow()
            .seed()
            .retained()
            .orElseThrow();
    assertInstanceOf(BoundSnapshot.Unknown.class, legacyBack.availability());
    assertInstanceOf(BoundSnapshot.Unlowered.class, unloweredBack.availability());
  }

  @Test
  void corruptRecipeIsEngineFault() {
    for (JsonValue value :
        List.of(
            JsonNull.NULL,
            new JsonObject(Map.of("tag", new JsonString("future"))),
            new JsonObject(Map.of("tag", new JsonString("ready"), "recipe", new JsonString("!"))),
            new JsonObject(
                Map.of("tag", new JsonString("ready"), "recipe", new JsonString("e30="))))) {
      var members = new TreeMap<>(Restart.snapshot(snapshot()).members());
      members.put("design", value);
      assertThrows(
          EngineFault.class, () -> Restart.read(seed(Map.of("retained", new JsonObject(members)))));
    }
  }

  private static Place.Position at(String path, int line, int column) {
    return new Place.Position(path, line, column);
  }

  /// A snapshot of two elements, one lowered into runs of every role and one not lowered, and a
  /// source whose bytes are no UTF-8.
  private static BoundSnapshot snapshot() {
    var lowered =
        new EditorResult.Element(
            "deck",
            "deck",
            "fixture.gate",
            at("b.ae", 1, 1),
            at("b.ae", 4, 2),
            at("b.ae", 1, 6),
            at("b.ae", 1, 10),
            Optional.of(new EditorResult.Box(-3, 0, 2, 7, 1, 9)),
            Optional.empty());
    var runs =
        List.of(
            new CellRuns.Run(-3, 0, 2, 4, EditorResult.Role.WRITE, Optional.of("minecraft:stone")),
            new CellRuns.Run(5, 0, 2, 1, EditorResult.Role.CLEAR, Optional.of("minecraft:air")),
            new CellRuns.Run(7, 1, 9, 2, EditorResult.Role.ADOPT, Optional.empty()));
    var unlowered =
        new EditorResult.Element(
            "pool",
            "pool",
            "kernel",
            at("a.ae", 2, 1),
            at("a.ae", 3, 2),
            at("a.ae", 2, 6),
            at("a.ae", 2, 10),
            Optional.empty(),
            Optional.empty());
    var sources = new TreeMap<String, EditorResult.Source>(CodePointOrder.INSTANCE);
    sources.put("a.ae", new EditorResult.Source("pool pool {}".getBytes(StandardCharsets.UTF_8)));
    sources.put("b.ae", new EditorResult.Source(new byte[] {(byte) 0xff, 'd', 0}));
    return new BoundSnapshot(
        "f".repeat(64),
        Map.of("a.ae", 3, "b.ae", -2),
        sources,
        List.of(
            new BoundSnapshot.Entry(lowered, Optional.of(runs)),
            new BoundSnapshot.Entry(unlowered, Optional.empty())));
  }

  /// A value as the front holds it: written to the pipe and read back.
  private static JsonValue piped(JsonValue value) {
    var read = (ReadResult.Accepted) CanonicalJson.read(CanonicalJson.write(value));
    return read.value();
  }

  private static JsonObject seed(Map<String, JsonValue> members) {
    var all = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    all.put("awaiting", new JsonArray(List.of()));
    all.put("blocked", JsonNull.NULL);
    all.put("buffers", new JsonArray(List.of()));
    all.put("compile", new JsonInteger(0));
    all.put("context", JsonNull.NULL);
    all.put("published", new JsonArray(List.of()));
    all.put("retained", JsonNull.NULL);
    all.putAll(members);
    return new JsonObject(all);
  }

  @Test
  void aRetainedSnapshotComesBackWithItsSourcesElementsAndRuns() {
    BoundSnapshot sent = snapshot();

    var seed = seed(Map.of("retained", piped(Restart.snapshot(sent))));
    var retained = Restart.read(seed).orElseThrow().seed().retained();
    assertTrue(retained.isPresent());
    BoundSnapshot back = retained.orElseThrow();

    assertEquals(sent.id(), back.id());
    assertEquals(sent.versions(), back.versions());
    assertEquals(sent.elements(), back.elements());
    assertEquals(sent.compile(), back.compile());
    assertEquals(sent.sources().keySet(), back.sources().keySet());
    for (String path : sent.sources().keySet()) {
      assertArrayEquals(sent.sources().get(path).bytes(), back.sources().get(path).bytes(), path);
    }
  }

  @Test
  void bindingNumberSurvivesRestartAndOlderSnapshotsHaveNoNumber() {
    BoundSnapshot old = snapshot();
    var numbered =
        new BoundSnapshot(
            old.id(),
            old.versions(),
            old.sources(),
            old.elements(),
            Optional.of(3),
            Optional.empty(),
            List.of(),
            Optional.empty());
    var serialized = Restart.snapshot(numbered);
    var back =
        Restart.read(seed(Map.of("compile", new JsonInteger(8), "retained", serialized)))
            .orElseThrow()
            .seed()
            .retained()
            .orElseThrow();
    assertEquals(Optional.of(3), back.compile());

    var legacy = new TreeMap<>(serialized.members());
    legacy.remove("compile");
    var restored =
        Restart.read(seed(Map.of("retained", new JsonObject(legacy))))
            .orElseThrow()
            .seed()
            .retained()
            .orElseThrow();
    assertTrue(restored.compile().isEmpty());
    assertEquals(old.elements(), restored.elements());
  }

  @Test
  void capturedDeclarationsValuesAndRangesSurviveRestart() {
    BoundSnapshot old = snapshot();
    var names = new java.util.LinkedHashMap<String, String>();
    names.put("second", "CHOICE");
    names.put("first", "NUMBER");
    names.put("middle", "RECORDS");
    names.put("slot", "SLOT");
    var field = new EditorResult.Field("use", "CHOICE", List.of("home", "shop"));
    var kind =
        new EditorResult.Kind(
            "fixture",
            "deck",
            names,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("first"),
            Map.of("second", List.of("a", "b")),
            Map.of("middle", List.of(field)));
    var group =
        new EditorResult.Group(
            "fixture",
            "traffic",
            names,
            Set.of("first"),
            Map.of("second", List.of("a", "b")),
            Map.of("middle", List.of(field)));
    var metadata =
        new EditorResult.Metadata(
            List.of(kind), Map.of("lib", List.of("fixture")), List.of(), List.of(group));
    var value = new EditorResult.Value(new JsonString("1/6"), at("b.ae", 2, 8), at("b.ae", 2, 12));
    var element = old.elements().getFirst().element();
    var populated =
        new EditorResult.Element(
            element.name(),
            element.kind(),
            element.component(),
            element.start(),
            element.end(),
            element.nameStart(),
            element.nameEnd(),
            element.box(),
            element.cells(),
            Map.of(
                "second",
                new EditorResult.Value(new JsonString("b"), at("b.ae", 1, 1), at("b.ae", 1, 4)),
                "first",
                value));
    var settings =
        new EditorResult.Setting(
            "traffic", "fixture", at("a.ae", 1, 1), at("a.ae", 2, 2), Map.of("first", value));
    var sent =
        new BoundSnapshot(
            old.id(),
            old.versions(),
            old.sources(),
            List.of(
                new BoundSnapshot.Entry(populated, old.elements().getFirst().runs()),
                old.elements().getLast()),
            Optional.of(3),
            Optional.of(metadata),
            List.of(settings),
            Optional.of(
                List.of(
                    new EditorResult.Input(
                        "library", "lib/site.ae", Optional.of("a".repeat(64))))));

    var back =
        Restart.read(
                seed(
                    Map.of(
                        "compile", new JsonInteger(8), "retained", piped(Restart.snapshot(sent)))))
            .orElseThrow()
            .seed()
            .retained()
            .orElseThrow();

    assertEquals(Optional.of(metadata), back.metadata());
    assertEquals(
        List.of("second", "first", "middle", "slot"),
        List.copyOf(back.metadata().orElseThrow().kinds().getFirst().members().keySet()));
    assertEquals(sent.settings(), back.settings());
    assertEquals(sent.inputs(), back.inputs());
    assertEquals(value, back.elements().getFirst().element().members().get("first"));
    assertEquals(sent.elements(), back.elements());
    assertEquals(Optional.of(3), back.compile());
  }

  @Test
  void malformedCapturedDeclarationsAreRefused() {
    var member =
        new JsonObject(
            Map.of(
                "name", new JsonString("size"),
                "type", new JsonString("UNKNOWN"),
                "optional", JsonBoolean.FALSE,
                "choices", new JsonArray(List.of()),
                "fields", new JsonArray(List.of())));
    var group =
        new JsonObject(
            Map.of(
                "component", new JsonString("fixture"),
                "name", new JsonString("settings"),
                "shape", new JsonArray(List.of(member))));
    var metadata =
        new JsonObject(
            Map.of(
                "kinds", new JsonArray(List.of()),
                "groups", new JsonArray(List.of(group)),
                "libraries", new JsonObject(Map.of()),
                "blocks", new JsonArray(List.of())));

    var checkpoint =
        new java.util.LinkedHashMap<>(
            CheckpointCodec.write(new BoundSnapshot("snap", Map.of(), Map.of(), List.of()))
                .members());
    checkpoint.put("metadata", metadata);
    assertThrows(
        IllegalStateException.class, () -> CheckpointCodec.read(new JsonObject(checkpoint)));
    var badChoices = new java.util.LinkedHashMap<>(member.members());
    badChoices.put("type", new JsonString("INTEGER"));
    badChoices.put("choices", new JsonArray(List.of(new JsonString("unexpected"))));
    var badGroup = new java.util.LinkedHashMap<>(group.members());
    badGroup.put("shape", new JsonArray(List.of(new JsonObject(badChoices))));
    var badMetadata = new java.util.LinkedHashMap<>(metadata.members());
    badMetadata.put("groups", new JsonArray(List.of(new JsonObject(badGroup))));
    checkpoint.put("metadata", new JsonObject(badMetadata));
    assertThrows(
        IllegalStateException.class, () -> CheckpointCodec.read(new JsonObject(checkpoint)));
  }

  @Test
  void registeredPartKindRetainsItsSlotDeclarationAfterRestart() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site");
    try (var paths = Files.walk(fixture)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(fixture.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "lowering",
            "owns-parts",
            "site",
            "parts.ae"),
        site.resolve("parts.ae"));
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    try (var workspace =
        new Workspace(
            site,
            EditorContext.start(EditorInputs.NONE),
            new Workspace.Threads(timer, workers),
            _ -> {})) {
      workspace.start();
      var retained = workspace.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow();
      var restored =
          Restart.read(seed(Map.of("retained", piped(Restart.snapshot(retained)))))
              .orElseThrow()
              .seed()
              .retained()
              .orElseThrow();
      var part =
          restored.metadata().orElseThrow().kinds().stream()
              .filter(kind -> kind.name().equals("bollard"))
              .findFirst()
              .orElseThrow();
      assertEquals("SLOT", part.members().get("slot"));
      var entry =
          restored.elements().stream()
              .filter(element -> element.element().kind().equals("bollard"))
              .findFirst()
              .orElseThrow();
      var projected =
          SnapshotProjection.members(
                  restored,
                  entry,
                  SourcePositions.Encoding.UTF32,
                  SnapshotProjection.Freshness.CURRENT)
              .orElseThrow();
      var members = (JsonArray) projected.members().get("members");
      assertTrue(
          members.elements().stream()
              .map(value -> (JsonObject) value)
              .anyMatch(value -> new JsonString("slot").equals(value.members().get("name"))));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void restoredValueRangeConvertsUsingRetainedUtf16Source() {
    String source = "sample one { text = \"😀\" mode = wide }";
    BoundSnapshot old = snapshot();
    var element = old.elements().getFirst().element();
    var range =
        new EditorResult.Value(new JsonString("wide"), at("b.ae", 1, 32), at("b.ae", 1, 36));
    var populated =
        new EditorResult.Element(
            element.name(),
            element.kind(),
            element.component(),
            element.start(),
            element.end(),
            element.nameStart(),
            element.nameEnd(),
            element.box(),
            element.cells(),
            Map.of("mode", range));
    var sent =
        new BoundSnapshot(
            old.id(),
            old.versions(),
            Map.of("b.ae", new EditorResult.Source(source.getBytes(StandardCharsets.UTF_8))),
            List.of(new BoundSnapshot.Entry(populated, Optional.empty())),
            Optional.of(2),
            Optional.empty(),
            List.of(),
            Optional.empty());

    var back =
        Restart.read(seed(Map.of("retained", piped(Restart.snapshot(sent)))))
            .orElseThrow()
            .seed()
            .retained()
            .orElseThrow();
    String restored = new String(back.sources().get("b.ae").bytes(), StandardCharsets.UTF_8);
    var positions = new SourcePositions(restored, SourcePositions.Encoding.UTF16);
    var retained = back.elements().getFirst().element().members().get("mode");
    assertEquals(
        Optional.of(new SourcePositions.Position(0, 32)),
        positions.atEnginePosition(retained.start()));
    assertEquals(
        Optional.of(new SourcePositions.Position(0, 36)),
        positions.atEnginePosition(retained.end()));
  }

  @Test
  void failedCompileRetainsReadyRecipe() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    Files.copy(fixture.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(fixture.resolve("floor.ae"), site.resolve("floor.ae"));
    copyStoredInputs(fixture);
    String source = "# 😀\n" + Files.readString(site.resolve("floor.ae"));
    byte[] declaration = "{\"uses\": []}\n".getBytes(StandardCharsets.UTF_8);
    byte[] shared = "# locked library\n".getBytes(StandardCharsets.UTF_8);
    var digest =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(
                            new JsonString("library.json"),
                            new JsonString(Fingerprint.of(declaration).text()))),
                    new JsonArray(
                        List.of(
                            new JsonString("shared.ae"),
                            new JsonString(Fingerprint.of(shared).text()))))));
    String library = ".ae/libraries/" + digest.digits();
    Files.createDirectories(site.resolve(library));
    Files.write(site.resolve(library).resolve("library.json"), declaration);
    Files.write(site.resolve(library).resolve("shared.ae"), shared);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\": {}, \"libraries\": {\"fixture.halls\": \"sha256:"
            + digest.digits()
            + "\"}}");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var threads = new Workspace.Threads(timer, workers);
    var context = EditorContext.start(EditorWorkspaceTest.BOTH);
    try {
      BoundSnapshot retained;
      JsonObject staleProjection;
      try (var first = new Workspace(site, context, threads, _ -> {})) {
        first.start();
        assertEquals(
            Optional.of(1),
            first.currentView().get(10, TimeUnit.SECONDS).bound().orElseThrow().compile());
        first.open("floor.ae", new OpenBuffers.Buffer(4, source));
        var current = first.currentView().get(10, TimeUnit.SECONDS);
        retained = current.bound().orElseThrow();
        assertInstanceOf(BoundSnapshot.Ready.class, retained.availability());
        assertEquals(Optional.of(2), retained.compile());
        assertTrue(
            retained.inputs().orElseThrow().stream()
                .anyMatch(input ->
                    input.path().equals(library + "/shared.ae") && input.digest().isPresent()));
        var currentProjection =
            (JsonObject)
                ((LspSession.Success)
                        SnapshotRequests.elements(current, SourcePositions.Encoding.UTF16))
                    .value();
        assertEquals(JsonBoolean.FALSE, currentProjection.members().get("stale"));
        first.change("floor.ae", new OpenBuffers.Buffer(5, "cells broken {"));
        var failed = first.currentView().get(10, TimeUnit.SECONDS);
        assertEquals(3, ((Workspace.Ready) failed.stage()).compile());
        assertEquals(retained, failed.bound().orElseThrow());
        staleProjection =
            (JsonObject)
                ((LspSession.Success)
                        SnapshotRequests.elements(failed, SourcePositions.Encoding.UTF16))
                    .value();
        assertEquals(JsonBoolean.TRUE, staleProjection.members().get("stale"));
        assertEquals(
            currentProjection.members().get("versions"), staleProjection.members().get("versions"));
        assertEquals(
            currentProjection.members().get("elements"), staleProjection.members().get("elements"));
      }
      var saved =
          seed(
              Map.of(
                  "compile",
                  new JsonInteger(3),
                  "retained",
                  piped(Restart.snapshot(retained)),
                  "buffers",
                  new JsonArray(
                      List.of(
                          Restart.buffer(
                              "floor.ae", new OpenBuffers.Buffer(5, "cells broken {"))))));
      var seed = Restart.read(saved).orElseThrow().seed();
      try (var second = new Workspace(site, context, threads, _ -> {})) {
        second.restore(seed);
        second.start();
        var failed = second.currentView().get(10, TimeUnit.SECONDS);
        var restored = failed.bound().orElseThrow();
        assertEquals(4, ((Workspace.Ready) failed.stage()).compile());
        assertEquals(Optional.of(2), restored.compile());
        assertEquals(retained.id(), restored.id());
        assertInstanceOf(BoundSnapshot.Ready.class, restored.availability());
        assertEquals(retained.versions(), restored.versions());
        assertEquals(retained.metadata(), restored.metadata());
        assertEquals(retained.inputs(), restored.inputs());
        assertEquals(retained.elements().getFirst().runs(), restored.elements().getFirst().runs());
        assertArrayEquals(
            retained.sources().get("floor.ae").bytes(), restored.sources().get("floor.ae").bytes());
        var restoredProjection =
            (JsonObject)
                ((LspSession.Success)
                        SnapshotRequests.elements(failed, SourcePositions.Encoding.UTF16))
                    .value();
        assertEquals(JsonBoolean.TRUE, restoredProjection.members().get("stale"));
        assertEquals(staleProjection, restoredProjection);
        assertEquals(
            new JsonInteger(4),
            ((JsonObject) restoredProjection.members().get("versions")).members().get("floor.ae"));
        var positions =
            new SourcePositions(
                new String(restored.sources().get("floor.ae").bytes(), StandardCharsets.UTF_8),
                SourcePositions.Encoding.UTF16);
        assertEquals(
            Optional.of(new SourcePositions.Position(0, 4)),
            positions.atEnginePosition(at("floor.ae", 1, 4)));
      }
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void buffersAContextAndWhatTheFrontAddsComeBackAsTheyWere() {
    BoundSnapshot retained = snapshot();
    var context =
        new EditorContext.Selection(
            new EditorContext.Chosen(new DigestPrefix("abcd"), EditorContext.Origin.COMMAND_LINE),
            new EditorContext.Chosen(new DigestPrefix("ef01"), EditorContext.Origin.INITIALIZATION),
            9);
    var buffers =
        new JsonArray(
            List.of(
                piped(Restart.buffer("a.ae", new OpenBuffers.Buffer(5, "a \"quoted\"\n"))),
                piped(Restart.buffer("b.ae", new OpenBuffers.Buffer(2, "")))));
    var seed =
        seed(
            Map.of(
                "awaiting", new JsonArray(List.of(new JsonString("b.ae"))),
                "blocked", new JsonString("abc"),
                "buffers", buffers,
                "compile", new JsonInteger(17),
                "context", piped(Restart.context(context)),
                "published", new JsonArray(List.of(new JsonString("c.ae"), new JsonString("a.ae"))),
                "retained", piped(Restart.snapshot(retained))));

    Restart back = Restart.read(seed).orElseThrow();

    assertEquals(
        Map.of(
            "a.ae",
            new OpenBuffers.Buffer(5, "a \"quoted\"\n"),
            "b.ae",
            new OpenBuffers.Buffer(2, "")),
        back.seed().buffers());
    assertEquals(List.of("a.ae", "b.ae"), List.copyOf(back.seed().buffers().keySet()));
    assertEquals(Set.of("b.ae"), back.seed().awaiting());
    assertEquals(Optional.of("abc"), back.seed().blocked());
    assertEquals(17, back.seed().compiles());
    assertEquals(Optional.of(context), back.seed().context());
    assertEquals(Set.of("a.ae", "c.ae"), back.published());
    BoundSnapshot restored = back.seed().retained().orElseThrow();
    assertEquals(retained.id(), restored.id());
    assertEquals(retained.versions(), restored.versions());
    assertEquals(retained.elements(), restored.elements());
    assertEquals(retained.compile(), restored.compile());
    assertEquals(retained.availability(), restored.availability());
    assertEquals(retained.sources().keySet(), restored.sources().keySet());
    for (String path : retained.sources().keySet()) {
      assertArrayEquals(retained.sources().get(path).bytes(), restored.sources().get(path).bytes());
    }
  }

  @Test
  void duplicateBufferPathsAreRejectedBeforeRestore() {
    var buffers =
        new JsonArray(
            List.of(
                Restart.buffer("a.ae", new OpenBuffers.Buffer(1, "first")),
                Restart.buffer("a.ae", new OpenBuffers.Buffer(2, "second")),
                Restart.buffer("b.ae", new OpenBuffers.Buffer(3, "later"))));

    assertThrows(IllegalStateException.class, () -> Restart.read(seed(Map.of("buffers", buffers))));
  }

  @Test
  void awaitingPathMustNameAnOpenBuffer() {
    var buffers =
        new JsonArray(
            List.of(
                Restart.buffer("a.ae", new OpenBuffers.Buffer(1, "first")),
                Restart.buffer("b.ae", new OpenBuffers.Buffer(2, "second"))));
    var partial = new JsonArray(List.of(new JsonString("b.ae"), new JsonString("b.ae")));
    var invalid = new JsonArray(List.of(new JsonString("b.ae"), new JsonString("missing.ae")));

    assertEquals(
        Set.of("b.ae"),
        Restart.read(seed(Map.of("buffers", buffers, "awaiting", partial)))
            .orElseThrow()
            .seed()
            .awaiting());
    assertThrows(
        IllegalStateException.class,
        () -> Restart.read(seed(Map.of("buffers", buffers, "awaiting", invalid))));
    assertThrows(
        IllegalStateException.class, () -> Restart.read(seed(Map.of("awaiting", partial))));
  }

  @Test
  void anEmptySelectionComesBackEmptyAndNoSeedIsNoRestart() {
    var context =
        new EditorContext.Selection(new EditorContext.Empty(), new EditorContext.Empty(), 0);

    var seed = seed(Map.of("context", piped(Restart.context(context))));

    assertEquals(Optional.of(context), Restart.read(seed).orElseThrow().seed().context());
    assertTrue(Restart.read(JsonNull.NULL).isEmpty());
  }

  @Test
  void aSeedWithAMemberMissingOrOfAnotherKindIsAFaultOfTheFront() {
    var noCompile = new TreeMap<>(seed(Map.of()).members());
    noCompile.remove("compile");

    assertThrows(IllegalStateException.class, () -> Restart.read(new JsonObject(noCompile)));
    assertThrows(
        IllegalStateException.class,
        () -> Restart.read(seed(Map.of("compile", new JsonString("1")))));
    assertThrows(
        IllegalStateException.class,
        () -> Restart.read(seed(Map.of("compile", new JsonInteger(1L << 40)))));
    assertThrows(IllegalStateException.class, () -> Restart.read(new JsonArray(List.of())));
  }

  @Test
  void seedNumbersAcceptBothIntBoundariesAndRefuseValuesOutsideThem() {
    assertEquals(
        Integer.MAX_VALUE,
        requireNonNull(
                assertDoesNotThrow(() ->
                    Restart.read(seed(Map.of("compile", new JsonInteger(Integer.MAX_VALUE))))))
            .orElseThrow()
            .seed()
            .compiles());
    assertEquals(
        Integer.MIN_VALUE,
        requireNonNull(
                assertDoesNotThrow(() ->
                    Restart.read(seed(Map.of("compile", new JsonInteger(Integer.MIN_VALUE))))))
            .orElseThrow()
            .seed()
            .compiles());
    assertThrows(
        IllegalStateException.class,
        () -> Restart.read(seed(Map.of("compile", new JsonInteger((long) Integer.MAX_VALUE + 1)))));
    assertThrows(
        IllegalStateException.class,
        () -> Restart.read(seed(Map.of("compile", new JsonInteger((long) Integer.MIN_VALUE - 1)))));
  }
}
