package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Yields;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.CapturedPhysics;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks opening a world without creating a lock or loading a component.
class WorldLayoutTest {
  private static final String WORLD = "world hall { format = 2 language = 1 }";
  private static final String ASSEMBLY =
      "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,-1,0] max = [15,15,15] } }";
  private static final String FORMAT = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
  private static final String IDENTITY = ".ae-world/format.json";
  private static final String HEADER = "bay/assembly.ae";

  @TempDir Path root;

  @BeforeEach
  void create() throws IOException {
    write("world.ae", WORLD);
    write(HEADER, ASSEMBLY);
    write(IDENTITY, FORMAT);
  }

  private void write(String path, String text) throws IOException {
    Path file = root.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  @Test
  void readersRefuseFabricatedIdentitiesEvenWhenTheFilesMatch() throws IOException {
    var opened = WorldLayout.open(root);
    assertTrue(PendingOperation.read(opened).isEmpty());
    write(".ae-conversion", "pending");
    var fabricated =
        new WorldView(
            root,
            opened.world(),
            opened.uses(),
            opened.assembly(),
            opened.dimension(),
            opened.bounds(),
            new WorldFormat(opened.legacyHistory(), opened.designPaths())) {};
    var captured = CapturedPhysics.absentWorld();
    assertThrows(IllegalArgumentException.class, () -> PendingOperation.read(fabricated));
    assertThrows(
        IllegalArgumentException.class,
        () -> captured.originalHistory(fabricated, opened.dimension()));
    assertThrows(IllegalArgumentException.class, () -> captured.builtCells(fabricated, Set.of()));
    assertThrows(
        IllegalArgumentException.class, () -> PendingOperation.read(new WorldView(fabricated) {}));
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(root));
  }

  @Test
  void aViewCannotAuthorizeOpeningAnInterruptedWorld() throws IOException {
    var validated = WorldLayout.open(root);
    write(".ae-conversion", "pending");
    var unchecked = new WorldView(validated) {};
    assertThrows(IllegalArgumentException.class, () -> PendingOperation.read(unchecked));
    assertThrows(IllegalArgumentException.class, () -> WorldLayout.checked(unchecked));
    assertThrows(IllegalArgumentException.class, () -> WorldLayout.forSolve(unchecked));
    assertThrows(
        IllegalArgumentException.class, () -> Engine.fetchRegistry(unchecked, "missing", "main"));
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(root));
  }

  @Test
  void sharedFetchRefusesAnUndeclaredDimensionBeforeReadingServers() throws IOException {
    var box = new SnapshotBox("minecraft:the_end", 0, 0, 1, 1);
    var ordinary = Engine.fetchSnapshot(WorldLayout.open(root), "missing", "main", box);
    assertTrue(ordinary instanceof Outcome.Refused<?>);
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    var shared = WorldLayout.discoverForSettlement(root);
    assertEquals(ordinary, Engine.fetchSnapshot(shared, "missing", "main", box));
    assertTrue(Files.notExists(root.resolve(".ae-world/snapshots")));
  }

  @Test
  void sharedFetchRequiresTheCurrentDeclarationAndWorldLock() throws IOException {
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    var world = WorldLayout.discoverForSettlement(root);
    var shared = (OpenedWorld) world;
    try (var _ = IndexFiles.planningLock(shared)) {
      assertThrows(EngineIoException.class, () -> Engine.fetchRegistry(world, "missing", "main"));
    }
    Files.delete(root.resolve(".ae-world/ownership/lock"));
    write(IDENTITY, FORMAT);
    assertThrows(EngineIoException.class, () -> Engine.fetchRegistry(world, "missing", "main"));
    assertTrue(Files.notExists(root.resolve(".ae-world/ownership/lock")));
  }

  @Test
  void solvingRequiresOneCheckedAssemblyAndCannotAuthorizeOrdinaryPublication() throws IOException {
    assertTrue(WorldLayout.discoverAssembly(root, "bay") instanceof WorldLayout);
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    var view = WorldLayout.discoverAssembly(root.resolve("amber"), "bay");
    assertEquals("bay", view.assembly());
    assertTrue(view instanceof OpenedWorld);
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.discoverAssembly(root, "other"));
    var solver = WorldLayout.forSolve(view);
    assertThrows(
        org.assemblyengine.engine.core.EngineIoException.class,
        () -> OpenedWorld.requireWritable(solver));
    assertEquals("bay", WorldLayout.capturedForSolve(root, Set.of("world.ae", HEADER)).assembly());
    for (var headers :
        List.of(
            Set.of(HEADER),
            Set.of("world.ae"),
            Set.of("world.ae", "../assembly.ae"),
            Set.of("world.ae", "other/assembly.ae"),
            Set.of("world.ae", "bay/sub/assembly.ae"),
            Set.of("world.ae", HEADER, "amber/assembly.ae"))) {
      assertThrows(WorldView.Invalid.class, () -> WorldLayout.capturedForSolve(root, headers));
    }
    Files.delete(root.resolve(HEADER));
    assertThrows(WorldView.Invalid.class, () -> solver.reopenForSolve(root));
    assertThrows(
        WorldView.Invalid.class,
        () -> WorldLayout.capturedForSolve(root, Set.of("world.ae", HEADER)));
  }

  @Test
  void readsTheExactHeadersAndIdentityFromTheContractFixture() throws IOException {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "worlds", "doorway.json");
    var parsed = (ReadResult.Accepted) CanonicalJson.readValue(Files.readAllBytes(fixture));
    var expected = (JsonObject) ((JsonObject) parsed.value()).members().get("expected");
    for (String path : List.of("world.ae", HEADER)) {
      write(path, ((JsonString) expected.members().get(path)).value());
    }
    byte[] identity = CanonicalJson.write(expected.members().get(IDENTITY));
    Files.write(root.resolve(IDENTITY), identity);
    Files.createDirectories(root.resolve(".ae-world/ownership"));
    Files.write(
        root.resolve(".ae-world/ownership/scope.json"),
        CanonicalJson.write(expected.members().get(".ae-world/ownership/scope.json")));

    var layout = WorldLayout.open(root);
    assertEquals("hall", layout.world());
    assertEquals("bay", layout.assembly());
    assertEquals("minecraft:overworld", layout.dimension());
    assertEquals(new Box(new Position(0, -1, 0), new Position(15, 15, 15)), layout.bounds());
    assertEquals(root.resolve("bay"), layout.assemblyRoot());
    assertEquals(root.resolve(".ae-world"), layout.store());
    assertEquals(root.resolve("world.lock"), layout.lock());
    assertEquals("bay.part", layout.scope().qualify("part"));
    assertEquals(Map.of(), layout.designPaths());
    var history = layout.legacyHistory().orElseThrow();
    assertEquals(1, history.receipts());
    assertEquals(0, history.acceptances());
    assertEquals(
        Optional.of("sha256:c9c990c46be862629c52acf390c043506d5339b67af57af794f98e53facc29a2"),
        history.manifest());
    assertEquals(
        "sha256:f2f6dd4a84d1c8b5ec2b80f90785edf453e0b100b663f306580d1d75f22782f7",
        history.archive());
    assertEquals(
        Optional.of("sha256:6f1ae7ca73fe7460df3fa85757e2ab8b2494b0e5089b578a8a3589f81d5db666"),
        history.plans().get("p-992437b4bcb6525f").manifest());
    assertArrayEquals(identity, Files.readAllBytes(root.resolve(IDENTITY)));
  }

  @Test
  void distinguishesMissingEvidenceFromAnAbsentPlanDirectory() throws IOException {
    assertEquals(Optional.empty(), WorldLayout.open(root).legacyHistory());
    write(
        IDENTITY,
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,"
            + "\"archive\":\"sha256:"
            + "0".repeat(64)
            + "\",\"assembly\":\"bay\","
            + "\"manifest\":null,\"plans\":{\"p-0123456789abcdef\":null},\"receipts\":2},\"world\":\"hall\"}");
    var history = WorldLayout.open(root).legacyHistory().orElseThrow();
    assertEquals(Optional.empty(), history.manifest());
    assertEquals(
        Map.of("p-0123456789abcdef", new WorldView.LegacyPlan(Optional.empty())), history.plans());
  }

  @Test
  void discoversOnlyAnEnclosingRootAndIgnoresIncidentalFiles() throws IOException {
    write("ae.lock", "stray");
    write(".ae/index/lock", "stray");
    write(".ae/jobs/one", "stray");
    write("bay/sub/assembly.ae", "cells part {}");
    write("bay/sub/world.ae", "cells other {}");
    write("world.ae", "world hall { language = 1 format = 2 uses = [\"fixture.parts\"] }");
    Path nested = root.resolve("bay/sub");
    assertEquals(root, WorldLayout.discover(nested).root());
    assertEquals(root, WorldLayout.infoRoot(nested));
    assertEquals(List.of("fixture.parts"), WorldLayout.open(root).uses());
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(nested));
    assertTrue(Files.notExists(root.resolve("world.lock")));
  }

  @Test
  void rejectsMisplacedDuplicateAndIllTypedMembers() throws IOException {
    for (String body :
        List.of(
            "format = 2",
            "language = 1",
            "format = 1 language = 1",
            "format = 2 language = 2",
            "format = 2 language = 1 language = 1",
            "format = 2 language = 1 dimension = \"x:y\"",
            "format = 2 language = 1 uses = [part]",
            "format = 2 language = 1 uses = [\"a\",\"a\"]")) {
      write("world.ae", "world hall { " + body + " }");
      refused("world.ae");
    }
    write("world.ae", WORLD + WORLD);
    refused("world.ae");
    write("world.ae", WORLD);
    for (String header :
        List.of(
            "assembly bay {}",
            ASSEMBLY.replace("bay", "other"),
            ASSEMBLY.replace("0,-1,0", "16,0,0"),
            ASSEMBLY.replace("minecraft:overworld", "bad"),
            ASSEMBLY.replace("bounds", "uses"),
            ASSEMBLY + ASSEMBLY)) {
      write(HEADER, header);
      refused(HEADER);
    }
  }

  @Test
  void readsDirectYieldsOnlyInAnOptedInWorld() throws IOException {
    write("world.ae", WORLD + "\nyields amber { to = [cyan, bay] }\nyields bay { to = [cyan] }");
    refused("world.ae");
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write("cyan/assembly.ae", ASSEMBLY.replace("bay", "cyan"));
    var view = OpenedWorld.readAssembly(root, "bay");
    assertEquals(
        List.of(
            new Yields.Pair("amber", "bay"),
            new Yields.Pair("amber", "cyan"),
            new Yields.Pair("bay", "cyan")),
        view.yields());
    assertEquals(
        Set.of("world.ae", HEADER),
        Engine.captureAssembly(root, "bay", EditorInputs.NONE, Map.of())
            .parsed()
            .sources()
            .keySet());
    refused(IDENTITY);
    assertTrue(Files.notExists(root.resolve("world.lock")));
  }

  @Test
  void rejectsInvalidYieldsBeforeSelectingAnAssembly() throws IOException {
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write("cyan/assembly.ae", ASSEMBLY.replace("bay", "cyan"));
    for (String declaration :
        List.of(
            "yields missing { to = [bay] }",
            "yields amber { to = [missing] }",
            "yields amber { to = [amber] }",
            "yields amber { to = [bay, bay] }",
            "yields amber { to = [bay] }\nyields amber { to = [cyan] }",
            "yields amber { to = [bay] }\nyields bay { to = [amber] }",
            "yields amber { to = [bay] }\nyields bay { to = [cyan] }\nyields cyan { to = [amber] }",
            "yields amber { to = [] }",
            "yields amber { to = [\"bay\"] }",
            "yields amber { to = [bay] extra = 1 }")) {
      write("world.ae", WORLD + "\n" + declaration);
      var error = assertThrows(WorldView.Invalid.class, () -> OpenedWorld.readAll(root));
      assertEquals("world.ae", error.path());
      assertTrue(error.getMessage().startsWith("AE4400 yields "), error.getMessage());
      assertTrue(error.getMessage().contains("ae plan --assembly"));
      if (declaration.equals("yields amber { to = [amber] }")) {
        SharedFindingExamples.check("AE4400", declaration);
      }
    }
  }

  @Test
  void admitsSiblingsOnlyForExplicitReadOnlySelection() throws IOException {
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber").replace("overworld", "the_end"));
    write("amber/parts.ae", "dab same {}");
    write("bay/parts.ae", "pin same {}");
    write("amber/data/input.bin", "amber");
    write("bay/data/input.bin", "bay");
    refused(HEADER);
    assertThrows(
        WorldView.Invalid.class,
        () -> Engine.captureAssembly(root, "amber", EditorInputs.NONE, Map.of()));
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    var capture =
        Engine.captureAssembly(
            root,
            "amber",
            EditorInputs.NONE,
            Map.of("bay/parts.ae", new byte[0], "bay/extra.ae", new byte[0]));
    assertEquals(
        Set.of("world.ae", "amber/assembly.ae", "amber/parts.ae"),
        capture.parsed().sources().keySet());
    assertTrue(
        capture.inputs().stream().anyMatch(input -> input.path().equals("amber/data/input.bin")));
    assertTrue(capture.inputs().stream().noneMatch(input -> input.path().startsWith("bay/")));
    assertEquals(
        Set.of("world.ae", HEADER, "bay/parts.ae"),
        Engine.captureAssembly(root, "bay", EditorInputs.NONE, Map.of())
            .parsed()
            .sources()
            .keySet());
    assertThrows(
        WorldView.Invalid.class,
        () -> Engine.captureAssembly(root, "other", EditorInputs.NONE, Map.of()));
    refused(IDENTITY);
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.discover(root.resolve("amber")));
    assertThrows(
        IllegalArgumentException.class,
        () -> WorldLayout.checked(OpenedWorld.readAssembly(root, "bay")));
    assertTrue(Files.notExists(root.resolve("world.lock")));
  }

  @Test
  void inspectionEchoesOnlySupportedSortedFeaturesAndListsEveryAssembly() throws IOException {
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber").replace("overworld", "the_end"));
    write(IDENTITY, FORMAT.replace("[]", "[\"published_values\",\"shared_claims\"]"));
    var fields = WorldInspection.inspect(root).members();
    var engine = ((JsonObject) fields.get("engine")).members();
    var features =
        new JsonArray(List.of(new JsonString("published_values"), new JsonString("shared_claims")));
    assertEquals(features, fields.get("features"));
    assertEquals(features, engine.get("features"));
    assertEquals(new JsonArray(List.of()), engine.get("write"));
    assertEquals(
        new JsonString("This world uses shared claims. Some commands are unavailable."),
        fields.get("reason"));
    assertEquals(JsonNull.NULL, fields.get("settlement"));
    var assemblies = ((JsonArray) fields.get("assemblies")).elements();
    assertEquals(2, assemblies.size());
    assertEquals(
        new JsonString("amber"), ((JsonObject) assemblies.getFirst()).members().get("name"));
    assertEquals(
        new JsonString("minecraft:the_end"),
        ((JsonObject) assemblies.getFirst()).members().get("dimension"));
    assertEquals(new JsonString("bay"), ((JsonObject) assemblies.getLast()).members().get("name"));
    for (String invalid :
        List.of(
            "[\"shared_claims\",\"published_values\"]",
            "[\"shared_claims\",\"shared_claims\"]",
            "[\"shared_claims\",\"unknown\"]",
            "[42]")) {
      write(IDENTITY, FORMAT.replace("[]", invalid));
      assertEquals(new JsonString("invalid"), WorldInspection.inspect(root).members().get("kind"));
    }
  }

  @Test
  void inspectionChecksPendingReceiptsForEitherAssembly() throws IOException {
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    var receipt = ".ae-world/history/entries/r-000000000001/receipt.json";
    write(
        receipt,
        "{\"assembly\":\"bay\",\"format\":2,\"kind\":\"apply\","
            + "\"receipt_id\":\"r-000000000001\",\"state\":\"prepared\",\"world\":\"hall\"}");
    assertEquals(new JsonString(receipt), WorldInspection.inspect(root).members().get("path"));
    Files.delete(root.resolve(HEADER));
    assertEquals(new JsonString(receipt), WorldInspection.inspect(root).members().get("path"));
    write(receipt, Files.readString(root.resolve(receipt)).replace("bay", "bad.name"));
    assertEquals(new JsonString("invalid"), WorldInspection.inspect(root).members().get("kind"));
  }

  @Test
  void ignoresTheSharedMarkerWhenTheFeatureIsOff() throws IOException {
    var marker = ".ae-world/.protection-shares-pending";
    write(marker, "{}");
    var layout = WorldLayout.open(root);
    assertTrue(PendingOperation.read(layout).isEmpty());
    assertTrue(PendingOperation.preflight(layout).isEmpty());
    assertEquals(new JsonString("world.ae"), WorldInspection.inspect(root).members().get("path"));
    assertTrue(
        Engine.settle(WorldLayout.discoverForSettlement(root), "missing.json")
            instanceof org.assemblyengine.engine.core.Outcome.Done<?>);
    assertEquals("{}", Files.readString(root.resolve(marker)));
  }

  @Test
  void staleLayoutCannotCreateALockOrRecoverAPublication() throws IOException {
    var layout = WorldLayout.open(root);
    var pending = root.resolve(".ae-world/.publish-pending");
    write(root.relativize(pending).toString(), "pending");
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    assertThrows(
        org.assemblyengine.engine.core.EngineIoException.class,
        () -> Engine.settle(layout, "servers.json"));
    assertTrue(Files.notExists(root.resolve(".ae-world/ownership")));
    assertTrue(Files.notExists(root.resolve(".ae-world/.publish.lock")));
    assertEquals("pending", Files.readString(pending));
  }

  @Test
  void rechecksTheDeclarationUnderAnAlreadyHeldIndexLock() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new org.assemblyengine.engine.receipt.ReceiptStore(layout);
    try (var lock = org.assemblyengine.engine.index.IndexFiles.lock(layout)) {
      write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
      assertThrows(
          org.assemblyengine.engine.core.EngineIoException.class,
          () ->
              org.assemblyengine.engine.index.IndexFiles.completePending(
                  lock, root, store, List.of()));
    }
  }

  @Test
  void checksRemovedAssemblyAgainstItsReceiptCompanion() throws IOException {
    write("amber/assembly.ae", ASSEMBLY.replace("bay", "amber"));
    write(IDENTITY, FORMAT.replace("[]", "[\"shared_claims\"]"));
    var directory = ".ae-world/history/entries/r-000000000001/";
    var bytes =
        Files.readAllLines(
                Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "first.jsonl"))
            .get(1)
            .replace("amber", "bay");
    write(directory + "claims.json", bytes);
    var hash =
        org.assemblyengine.canonical.json.Fingerprint.of(
                Files.readAllBytes(root.resolve(directory + "claims.json")))
            .text();
    var receipt =
        "{\"assembly\":\"bay\",\"claims\":\""
            + hash
            + "\",\"features\":[\"shared_claims\"],\"format\":2,\"index\":{\"after\":\""
            + hash
            + "\"},\"kind\":\"apply\",\"receipt_id\":\"r-000000000001\",\"state\":\"done\",\"world\":\"hall\"}";
    write(directory + "receipt.json", receipt);
    Files.delete(root.resolve(HEADER));
    assertEquals(new JsonString("world"), WorldInspection.inspect(root).members().get("kind"));
    write(directory + "receipt.json", receipt.replace("bay", "other"));
    assertEquals(new JsonString("invalid"), WorldInspection.inspect(root).members().get("kind"));
    write(directory + "receipt.json", receipt);
    write(directory + "claims.json", bytes.replace("bay", "other"));
    assertEquals(new JsonString("invalid"), WorldInspection.inspect(root).members().get("kind"));
  }

  @Test
  void rejectsInconsistentOrNoncanonicalIdentity() throws IOException {
    for (String text :
        List.of(
            FORMAT + "\n",
            FORMAT.replace("hall", "other"),
            FORMAT.replace("2", "3"),
            FORMAT.replace("[]", "[\"future\"]"),
            FORMAT.replace("[]", "[\"x\",\"x\"]"),
            FORMAT.replace("[]", "[\"z\",\"a\"]"),
            FORMAT.replace("[]", "[],\"extra\":null"),
            FORMAT.replace("[]", "[],\"features\":[]"))) {
      write(IDENTITY, text);
      refused(IDENTITY);
    }
    Files.delete(root.resolve(IDENTITY));
    refused(IDENTITY);
  }

  @Test
  void refusesCompetingRootsAndInterruptedOperationsBeforeOpening() throws IOException {
    for (String path :
        List.of(
            "site.ae",
            "receipts",
            "index",
            ".ae-conversion",
            "other/assembly.ae",
            "bay/sub/world.ae")) {
      write(path, path.endsWith("world.ae") ? WORLD : "x");
      refused(path);
      Files.delete(root.resolve(path));
    }
    write("bay/sub/world.ae", WORLD);
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.discover(root.resolve("bay/sub")));
    assertThrows(WorldView.Invalid.class, () -> WorldLayout.infoRoot(root.resolve("bay/sub")));
  }

  @Test
  void rejectsLinkedStoreBeforeReadingItsDecisionOrFormat() throws IOException {
    var store = root.resolve(".ae-world");
    var other = Files.move(store, root.resolve("other"));
    Files.createSymbolicLink(store, other);
    Files.writeString(other.resolve(".activation-pending"), "pending");
    refused(".ae-world");
    var verdict = WorldInspection.inspect(root).members();
    assertEquals(new JsonString("invalid"), verdict.get("kind"));
    assertEquals(new JsonString(".ae-world"), verdict.get("path"));
    Files.delete(other.resolve(".activation-pending"));
    Files.writeString(other.resolve("format.json"), "invalid");
    refused(".ae-world");
  }

  @Test
  void rejectsLinkedStoreParentsAndRechecksLocksAfterOpening() throws IOException {
    var legacy = Files.createDirectories(root.resolve(".ae/old"));
    for (var directory :
        List.of(
            "components",
            "libraries",
            "registry",
            "fetches",
            "manifests",
            "jobs",
            "bindings",
            "reviews",
            "fidelity",
            "history",
            "ownership")) {
      var path = root.resolve(".ae-world").resolve(directory);
      Files.createSymbolicLink(path, legacy);
      refused(".ae-world/" + directory);
      Files.delete(path);
    }
    var layout = WorldLayout.open(root);
    Files.createSymbolicLink(layout.store().resolve("snapshots"), legacy);
    assertThrows(
        org.assemblyengine.engine.core.EngineIoException.class,
        () -> org.assemblyengine.engine.store.StoreLocks.plan(layout));
    try (var contents = Files.list(legacy)) {
      assertEquals(0, contents.count());
    }
  }

  @Test
  void refusesSymlinkedHeaders() throws IOException {
    Path header = root.resolve(HEADER);
    Path copy = Files.move(header, root.resolve("copy"));
    Files.createSymbolicLink(header, copy);
    refused(HEADER);
  }

  private void refused(String path) {
    var failure = assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(root));
    assertEquals(path, failure.path());
    assertTrue(!failure.getMessage().isBlank());
  }
}
