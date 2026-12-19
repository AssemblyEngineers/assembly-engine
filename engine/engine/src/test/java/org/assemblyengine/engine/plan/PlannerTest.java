package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins `ae plan` end to end below the command line: what a site and its two stored files make,
/// what is refused and at which input, and that a refusal writes nothing. It covers the stored
/// files the plan reads and the ownership recheck against the index.
class PlannerTest {
  private static final int ROUTE_LINE = 1;
  private static final int ROUTE_COLUMN = 7;
  private static final int FIRST_BLOCK = 0;
  private static final int LAST_BLOCK_IN_CHUNK = 15;
  private static final int PREVIOUS_CHUNK_EDGE = 14;
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String SHAPES_JAR =
      "762b97669624aa73da5323ff7c489f6a9824c19ab6e5c53b8fa0f00891ad3bef.jar";
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [15, 15, 15]
        }
      }
      """;
  private static final String FLOOR =
      """
      cells floor {
        box = {
          min = [0, 0, 0]
          max = [1, 0, 0]
        }
        block = "minecraft:stone"
      }
      """;

  @TempDir Path site;

  private void write(String path, String content) throws IOException {
    write(path, content.getBytes(StandardCharsets.UTF_8));
  }

  private void write(String path, byte[] bytes) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  private void copyFixture(String path) throws IOException {
    Path source = FIXTURES.resolve(path).resolve("site");
    try (var files = Files.walk(source)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        write(source.relativize(file).toString(), Files.readAllBytes(file));
      }
    }
  }

  private DigestPrefix storedPrefix(String directory) throws IOException {
    return new DigestPrefix(StoredNames.selector(site.resolve(directory)).digits().substring(0, 4));
  }

  private EditorResult facade() throws Exception {
    return new Engine(site)
        .compileForEditor(
            new EditorInputs(
                Optional.of(storedPrefix(".ae/snapshots")),
                Optional.of(storedPrefix(".ae/registry"))),
            Map.of());
  }

  @Test
  void aBoundCompileRetainsItsRegisteredLoadAndSiteUses() throws IOException {
    Path fixture = FIXTURES.resolve("authoring/worker-routes");
    write("ae.lock", Files.readAllBytes(fixture.resolve("ae.lock")));
    try (var jars = Files.list(fixture.resolve(".ae/components"))) {
      for (Path jar : jars.toList()) {
        write(".ae/components/" + jar.getFileName(), Files.readAllBytes(jar));
      }
    }
    write("site.ae", SITE.replace("bounds = {", "uses = [\"fixture.earthworks\"]\n  bounds = {"));

    EditorResult result = new Engine(site).compileForEditor(EditorInputs.NONE, Map.of());
    var load = result.bound().orElseThrow().registeredLoad().orElseThrow();
    assertEquals(List.of("fixture.earthworks"), load.uses());
    assertEquals(
        Map.of(
            "fixture.earthworks",
                "sha256:84a4e6504260bb4052ba5abab74d4f1f97f84330bf929b8232c2be8aba5056e9",
            "fixture.infrastructure",
                "sha256:f9b33d41c21ecd8518bbaba9347109168998706c9eb29fa28ab0c813e9fbe4f7",
            "fixture.transport",
                "sha256:8aa36406f754c0494c2fe3b92edfa1ef92a7144a805f69467fff93662f022357"),
        load.fingerprints());
    write("ae.lock", "{}");
    assertEquals(3, load.fingerprints().size());
    assertTrue(result.bound().orElseThrow().elements().isEmpty());
  }

  // Stores bytes under the digest of themselves, as the snapshot store would, and returns it.
  private String store(StoredKind kind, byte[] bytes) throws IOException {
    String digest = StoreReader.digest(bytes);
    write(kind.path(digest), bytes);

    return digest;
  }

  private String storeSnapshot(String dimension) throws IOException {
    return storeSnapshot(dimension, 1728000);
  }

  // A snapshot of the same chunk at another tick has another content hash.
  private String storeSnapshot(String dimension, long tick) throws IOException {
    var snapshot =
        new Snapshot(
            dimension, tick, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(PlanData.air(0, 0, 16)));
    return store(StoredKind.SNAPSHOT, snapshot.toBytes());
  }

  private String storeRegistry() throws IOException {
    return store(StoredKind.REGISTRY, PlanData.registry().toBytes());
  }

  private Outcome<Planned> plan(String snapshot, String registry) throws IOException {
    return plan(BUILD, snapshot, registry);
  }

  private Outcome<Planned> plan(String build, String snapshot, String registry) throws IOException {
    return new Planner(site, build).plan(new DigestPrefix(snapshot), new DigestPrefix(registry));
  }

  private List<String> refusal(Outcome<Planned> outcome) {
    return described(((Outcome.Refused<Planned>) outcome).findings());
  }

  private Planned planned(Outcome<Planned> outcome) {
    return assertInstanceOf(Planned.class, assertInstanceOf(Outcome.Done.class, outcome).value());
  }

  private List<String> described(List<Finding> findings) {
    return findings.stream()
        .map(finding -> {
          var named = assertInstanceOf(Finding.Named.class, finding);
          return named.code().text()
              + " "
              + named.cause().text()
              + " "
              + named.name()
              + " "
              + place(finding.place());
        })
        .toList();
  }

  private static String place(Place place) {
    return switch (place) {
      case Place.None _ -> "-";
      case Place.WholeFile file -> file.path();
      case Place.Position at -> at.path() + ":" + at.line() + ":" + at.column();
    };
  }

  private static String fingerprint(String text) {
    return Fingerprint.of(text.getBytes(StandardCharsets.UTF_8)).text();
  }

  private void assertNoPlan() {
    assertFalse(Files.exists(site.resolve(".ae/plans")));
  }

  private static String text(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  @Test
  void solvedDataPreflightSkipsTheRealPlannerLowererAndReportsItsCause() throws Exception {
    var route = new SolvedRoute();
    route.assertInvalidData();
    route.assertInvalidDataWithWrongDimension();
    route.assertCapturedDataSurvivesDeletion();
    route.assertInvalidDirectoryEntries();
  }

  /// A real component registration records every call. A refusal must leave this history untouched,
  /// and both successful compiles must use the payload captured before deletion.
  private final class SolvedRoute {
    private static final String SOLVED = "data/solved/route.solved";
    private static final String SOURCE =
        SITE.replace("bounds = {", "uses = [\"fixture.test\"]\n  bounds = {");

    private final List<String> called = new ArrayList<>();
    private final List<ByteBuffer> payloads = new ArrayList<>();
    private final List<ByteBuffer> rawFiles = new ArrayList<>();
    private final Loaded components = routeComponent();
    private final DigestPrefix snapshot;
    private final StoredInputs.Loaded stored;

    SolvedRoute() throws Exception {
      copyFixture("lowering/base");
      write("site.ae", SOURCE);
      write("route.ae", "route route {}\n");
      snapshot = storedPrefix(".ae/snapshots");
      DigestPrefix registry = storedPrefix(".ae/registry");
      stored =
          ((Outcome.Done<StoredInputs.Loaded>)
                  StoredInputs.load(new SnapshotStore(site), snapshot, registry))
              .value();
    }

    private Loaded routeComponent() {
      var registration =
          new Registration(
              "route",
              "fixture.test",
              List.of(
                  Member.solvedDataFile(new Name("solved")),
                  Member.solvedDataFile(new Name("tail")),
                  Member.optional(new Name("raw"), Member.Type.DATA_FILE)),
              List.of(),
              List.of(),
              new Lowers.Forms(element -> {
                called.add(element.name().text());
                payloads.add(element.dataFile(new Name("solved")));
                var raw = new Name("raw");
                if (element.has(raw)) rawFiles.add(element.dataFile(raw));
                return List.of();
              }),
              new TreeMap<>());
      return new Loaded(
          List.of(registration),
          List.of("fixture.test"),
          List.of(),
          Conditions.NONE,
          List.of(),
          List.of(),
          Map.of(),
          Map.of(),
          Map.of(),
          Optional.empty(),
          Map.of());
    }

    private Planner.Compiling inputs(Planner.CompileMode mode) {
      return new Planner.Compiling(
          snapshot, stored, components, OptionalInt.empty(), Map.of(), mode, List.of());
    }

    private Planner.Compilation compileFromDisk() throws Exception {
      return new Planner(site, BUILD)
          .compile(
              inputs(Planner.CompileMode.EDITOR),
              SiteDirectory.captureWithDisk(site, List.of(), Map.of()),
              SiteDirectory.captureData(site, List.of()));
    }

    void assertInvalidData() throws Exception {
      write(SOLVED, new byte[] {1});
      var result = compileFromDisk();
      var built = ((Outcome.Done<CompiledPlan>) result.outcome()).value();
      assertEquals(List.of("AE3005 invalid route route.ae:1:7"), described(built.findings()));
      assertEquals(List.of(), called);
      assertInstanceOf(Lowered.Unresolved.class, result.lowered().orElseThrow().getFirst());
      assertEquals(
          Map.of("solved", EditorResult.SolveState.INVALID, "tail", EditorResult.SolveState.ABSENT),
          result.solved().get("route"));
    }

    void assertInvalidDataWithWrongDimension() throws Exception {
      write("site.ae", SOURCE.replace("minecraft:overworld", "minecraft:the_end"));
      var otherDimension = compileFromDisk();
      var blocked = ((Outcome.Done<CompiledPlan>) otherDimension.outcome()).value();
      assertTrue(
          blocked.findings().stream()
              .anyMatch(f -> f.code() == Code.SOLVED_DATA && f.cause() == Cause.INVALID));
      assertTrue(blocked.findings().size() > 1);
      assertEquals(List.of(), called);
      assertTrue(otherDimension.lowered().isEmpty());
    }

    private byte[] envelope(int eastEdge) {
      var at = new Place.Position("route.ae", ROUTE_LINE, ROUTE_COLUMN);
      var target =
          new EditorResult.Element(
              "route", "route", "fixture.test", at, at, at, at, Optional.empty(), Optional.empty());
      var metadata = EditorProjection.metadata(components, List.of());
      var constraints =
          new EditorResult.SiteConstraints(
              new EditorResult.Box(
                  FIRST_BLOCK,
                  FIRST_BLOCK,
                  FIRST_BLOCK,
                  eastEdge,
                  LAST_BLOCK_IN_CHUNK,
                  LAST_BLOCK_IN_CHUNK),
              Map.of());
      return SolvedData.write(
          SolvedContext.of(
              new EditorResult.SolvedBinding(
                  metadata, List.of("fixture.test"), constraints, List.of(target), List.of()),
              "route",
              "solved"),
          new byte[] {7});
    }

    void assertCapturedDataSurvivesDeletion() throws Exception {
      write("site.ae", SOURCE);
      write("route.ae", "route route { raw = \"solved/route.solved\" }\n");
      var designs = SiteDirectory.captureWithDisk(site, List.of(), Map.of());
      var compiling = inputs(Planner.CompileMode.EDITOR);
      byte[] stale = envelope(PREVIOUS_CHUNK_EDGE);
      write(SOLVED, stale);
      var staleResult =
          new Planner(site, BUILD)
              .compile(compiling, designs, SiteDirectory.captureData(site, List.of()));
      var staleBuilt = ((Outcome.Done<CompiledPlan>) staleResult.outcome()).value();
      assertEquals(List.of("AE3005 stale route route.ae:1:7"), described(staleBuilt.findings()));
      assertEquals(
          Map.of("solved", EditorResult.SolveState.STALE, "tail", EditorResult.SolveState.ABSENT),
          staleResult.solved().get("route"));
      assertEquals(List.of(), called);
      byte[] valid = envelope(LAST_BLOCK_IN_CHUNK);
      write(SOLVED, valid);
      var captured = SiteDirectory.captureData(site, List.of());
      Files.delete(site.resolve(SOLVED));
      write("data/solved/route.tail", new byte[] {1});
      var validResult = new Planner(site, BUILD).compile(compiling, designs, captured);
      assertEquals(List.of("route"), called);
      assertEquals(List.of(ByteBuffer.wrap(new byte[] {7})), payloads);
      assertEquals(List.of(ByteBuffer.wrap(valid)), rawFiles);
      assertEquals(
          Map.of("solved", EditorResult.SolveState.CURRENT, "tail", EditorResult.SolveState.ABSENT),
          validResult.solved().get("route"));
      assertTrue(
          validResult.inputs().orElseThrow().stream()
              .noneMatch(input -> input.path().equals("data/solved/route.tail")));
      Files.delete(site.resolve("data/solved/route.tail"));

      var accepted = ((Outcome.Done<CompiledPlan>) validResult.outcome()).value();
      var manifest =
          PlanFiles.withoutInfo(accepted.files().files().get(PlanFiles.MANIFEST)).orElseThrow();
      assertEquals(
          new JsonArray(List.of(new JsonString(SOLVED))), manifest.members().get("data_files"));
      var envelope = new Site.ModelFile(SOLVED, Fingerprint.of(valid).text());
      assertEquals(
          new JsonString(ModelHash.of(accepted.site().files(), List.of(envelope))),
          manifest.members().get("model"));

      assertSolvedDigests(validResult, valid);
      assertSolvedDigests(staleResult, stale);

      // Neither compile may reopen the convention-bound file for lowering or the manifest.
      var planning = inputs(Planner.CompileMode.PLAN);
      var planned = new Planner(site, BUILD).compile(planning, designs, captured);
      var plan = ((Outcome.Done<CompiledPlan>) planned.outcome()).value().files();
      assertEquals(List.of("route", "route"), called);
      assertEquals(
          List.of(ByteBuffer.wrap(new byte[] {7}), ByteBuffer.wrap(new byte[] {7})), payloads);
      assertEquals(List.of(ByteBuffer.wrap(valid), ByteBuffer.wrap(valid)), rawFiles);
      assertEquals(
          PlanFiles.withoutInfo(accepted.files().files().get(PlanFiles.MANIFEST)),
          PlanFiles.withoutInfo(plan.files().get(PlanFiles.MANIFEST)));
      write("route.ae", "route route {}\n");
    }

    void assertInvalidDirectoryEntries() throws Exception {
      Files.createDirectory(site.resolve("data/solved/old"));
      Files.createSymbolicLink(site.resolve("data/solved/route.tail"), site.resolve("missing"));
      var invalidDirectory = compileFromDisk();
      var refused = (Outcome.Refused<CompiledPlan>) invalidDirectory.outcome();
      assertEquals(
          List.of("data/solved/old", "data/solved/route.tail"),
          refused.findings().stream()
              .map(finding -> ((Finding.Named) finding).name())
              .sorted()
              .toList());
      assertTrue(
          invalidDirectory.inputs().orElseThrow().stream()
              .noneMatch(input -> input.path().equals("data/solved/route.tail")));
    }
  }

  /// Checks the complete envelope against the captured named digest, not its payload or its path.
  private static void assertSolvedDigests(Planner.Compilation compilation, byte[] envelope) {
    var capture = EditorProjection.of(compilation).bound().orElseThrow().authoring().orElseThrow();
    var members = new JsonObject(Map.of());
    var file = new JsonString(Fingerprint.of(envelope).text());
    var files = new JsonObject(Map.of("solved", file, "raw", file));
    var expectedOwn = Fingerprint.of(new JsonObject(Map.of("members", members)));
    var expectedNamed =
        Fingerprint.of(new JsonObject(Map.of("members", members, "data_files", files)));

    var hex = java.util.HexFormat.of();
    assertEquals(expectedOwn.digits(), hex.formatHex(capture.own().get("route").bytes()));
    assertEquals(expectedNamed.digits(), hex.formatHex(capture.named().get("route").bytes()));
  }

  @Test
  void nonpublishingCompileReturnsTheSameFindingsWithoutWriting() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("minecraft:stone", "minecraft:glass"));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var planner = new Planner(site, BUILD);

    Outcome<CompiledPlan> result =
        planner.compile(new DigestPrefix(snapshot), new DigestPrefix(registry));

    var built = ((Outcome.Done<CompiledPlan>) result).value();
    assertEquals(List.of("AE5001 unlisted_block floor floor.ae:1:7"), described(built.findings()));
    assertNoPlan();
    assertFalse(Files.exists(site.resolve(".ae/protections.json")));
    assertEquals(built.findings(), planned(plan(snapshot, registry)).findings());
  }

  @Test
  void nonpublishingCompileRefusesBeforeWritingWhenTheSiteDoesNotBind() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", "cells floor {\n  block =\n}\n");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<CompiledPlan> result =
        new Planner(site, BUILD).compile(new DigestPrefix(snapshot), new DigestPrefix(registry));

    var refused = (Outcome.Refused<CompiledPlan>) result;
    assertFalse(refused.findings().isEmpty());
    assertNoPlan();
    assertFalse(Files.exists(site.resolve(".ae/protections.json")));
    assertEquals(
        refused.findings(), ((Outcome.Refused<Planned>) plan(snapshot, registry)).findings());
  }

  @Test
  void orphanFilesRefusePublicationWhilePrivateStoresAreNotLowererInputs() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var planner = new Planner(site, BUILD);
    var before =
        ((Outcome.Done<CompiledPlan>)
                planner.compile(new DigestPrefix(snapshot), new DigestPrefix(registry)))
            .value();

    write("data/stores/fixture.test/floor", "private");
    var after =
        ((Outcome.Done<CompiledPlan>)
                planner.compile(new DigestPrefix(snapshot), new DigestPrefix(registry)))
            .value();
    assertEquals(before.site().dataFiles(), after.site().dataFiles());
    assertTrue(after.site().dataFiles().isEmpty());
    assertArrayEquals(
        before.files().files().get(PlanFiles.MANIFEST),
        after.files().files().get(PlanFiles.MANIFEST));

    String orphan = "data/solved/floor.grade";
    write(orphan, "orphan");
    var refused = (Outcome.Refused<Planned>) plan(snapshot, registry);
    assertEquals(
        List.of(
            new Finding.Named(
                Code.ORPHAN_SOLVED_FILE,
                Cause.NOT_ACCEPTED,
                new Place.WholeFile("site.ae"),
                orphan)),
        refused.findings());
    assertNoPlan();

    Files.delete(site.resolve(orphan));
    Files.delete(site.resolve("floor.ae"));
    assertInstanceOf(Outcome.Done.class, plan(snapshot, registry));
  }

  @Test
  void nonpublishingCompileReadsStoredInputsBeforeComponentsAndComponentsBeforeLanguage()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", "cells floor {\n");
    write("ae.lock", "{");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var planner = new Planner(site, BUILD);

    var missing =
        (Outcome.Refused<CompiledPlan>)
            planner.compile(new DigestPrefix("0000"), new DigestPrefix(registry));
    assertEquals(List.of("AE8003 unknown 0000 -"), described(missing.findings()));

    var components =
        (Outcome.Refused<CompiledPlan>)
            planner.compile(new DigestPrefix(snapshot), new DigestPrefix(registry));
    var lock = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);
    assertEquals(lock.findings(), components.findings());
    assertFalse(components.findings().isEmpty());

    Files.delete(site.resolve("ae.lock"));
    var language =
        (Outcome.Refused<CompiledPlan>)
            planner.compile(new DigestPrefix(snapshot), new DigestPrefix(registry));
    assertEquals("AE1001", language.findings().getFirst().code().text());
    assertNoPlan();
  }

  @Test
  void editorCompileRetainsBindingOnFormRefusal() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("min = [0, 0, 0]", "min = [-1, 0, 0]"));
    write("data/unused.txt", "captured");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var result =
        new Planner(site, BUILD)
            .compileForEditor(new DigestPrefix(snapshot), new DigestPrefix(registry), Map.of());

    assertEquals(
        "AE3001",
        ((Outcome.Refused<CompiledPlan>) result.outcome()).findings().getFirst().code().text());
    assertEquals("floor", result.elements().orElseThrow().getFirst().name());
    write("data/unused.txt", "changed");
    assertEquals(
        "captured",
        new String(result.data().orElseThrow().get("data/unused.txt"), StandardCharsets.UTF_8));
    assertNoPlan();
  }

  @Test
  void editorCompileDoesNotRetainBindingOnSyntaxRefusal() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", "cells broken {");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var result =
        new Planner(site, BUILD)
            .compileForEditor(new DigestPrefix(snapshot), new DigestPrefix(registry), Map.of());

    assertEquals(
        "AE1001",
        ((Outcome.Refused<CompiledPlan>) result.outcome()).findings().getFirst().code().text());
    assertTrue(result.elements().isEmpty());
    assertNoPlan();
  }

  @Test
  void editorCompileProducesNoPlanBytes() throws IOException {
    write("site.ae", SITE);
    write(
        "floor.ae",
        FLOOR.replace("minecraft:stone", "minecraft:glass")
            + "downgrade floor {\n  code = \"AE4171\"\n  reason = \"Shored up by hand.\"\n}\n");
    var snapshot = new DigestPrefix(storeSnapshot("minecraft:overworld"));
    var registry = new DigestPrefix(storeRegistry());
    // Only a plan's bytes record the engine build, and a lone surrogate cannot be written to them.
    var unwritable = new Planner(site, "\uD800");

    EditorResult edited = unwritable.editor(snapshot, registry, Map.of());

    assertEquals(
        List.of(
            "AE5001 unlisted_block floor floor.ae:1:7", "AE5470 not_raised floor floor.ae:9:10"),
        described(edited.findings().stream().map(EditorResult.Diagnostic::finding).toList()));
    EditorResult reference = new Planner(site, BUILD).editor(snapshot, registry, Map.of());
    assertEquals(reference.findings(), edited.findings());
    assertEquals(reference.status(), edited.status());
    assertNoPlan();
    assertThrows(IllegalArgumentException.class, () -> unwritable.plan(snapshot, registry));
    assertNoPlan();
  }

  @Test
  void editorCompileRetainsCellsFromItsLoweringPass() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var result =
        new Planner(site, BUILD)
            .compileForEditor(new DigestPrefix(snapshot), new DigestPrefix(registry), Map.of());

    assertEquals(2, result.cells().orElseThrow().get("floor").size());
    assertEquals(
        EditorCells.Role.WRITE, result.cells().orElseThrow().get("floor").getFirst().role());
    assertNoPlan();
  }

  @Test
  void editorCompileRetainsTheDesignCellsOfItsLoweringPass() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var result =
        new Planner(site, BUILD)
            .editor(new DigestPrefix(snapshot), new DigestPrefix(registry), Map.of());
    var design = result.bound().orElseThrow().design().orElseThrow();

    // The compile has not worked the cells out for nobody to ask for them.
    assertFalse(design.isWorkedOut());
    assertEquals(
        List.of(
            new DesignCells.Owned(
                0,
                0,
                0,
                2,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "floor",
                false,
                false)),
        design.get().runs());
    assertTrue(design.isWorkedOut());
    assertNoPlan();
  }

  @Test
  void aCompileThatBoundButDidNotLowerHasNoDesignCells() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("min = [0, 0, 0]", "min = [-1, 0, 0]"));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var result =
        new Planner(site, BUILD)
            .editor(new DigestPrefix(snapshot), new DigestPrefix(registry), Map.of());

    assertEquals("floor", result.bound().orElseThrow().elements().getFirst().name());
    assertTrue(result.bound().orElseThrow().design().isEmpty());
  }

  @Test
  void editorResultExposesTheCapturedInputsAndBoundCells() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    write("data/unused.txt", "data");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    byte[] overlay =
        FLOOR.replace("minecraft:stone", "minecraft:glass").getBytes(StandardCharsets.UTF_8);

    var result =
        new Planner(site, BUILD)
            .editor(
                new DigestPrefix(snapshot),
                new DigestPrefix(registry),
                Map.of("floor.ae", overlay));
    var bound = result.bound().orElseThrow();
    var floor = bound.elements().getFirst();
    assertEquals("floor", floor.name());
    assertEquals(2, floor.cells().orElseThrow().size());
    assertEquals("minecraft:glass", floor.cells().orElseThrow().getFirst().block().orElseThrow());
    assertEquals(1, floor.box().orElseThrow().maxX());
    assertTrue(
        bound.inputs().stream()
            .anyMatch(input ->
                input.kind().equals("disk")
                    && input.path().equals("floor.ae")
                    && input.digest().orElseThrow().equals(fingerprint(FLOOR).substring(7))));
    assertTrue(
        bound.inputs().stream()
            .anyMatch(
                input -> input.kind().equals("data") && input.path().equals("data/unused.txt")));
    assertTrue(
        bound.inputs().stream()
            .anyMatch(input -> input.kind().equals("lock") && input.digest().isEmpty()));
    overlay[0] = 0;
    result.sources().get("floor.ae").bytes()[0] = 0;
    assertEquals((byte) 'c', result.sources().get("floor.ae").bytes()[0]);
    assertNoPlan();
  }

  @Test
  void editorResultDistinguishesEmptyBindingFromSyntaxRefusal() throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var planner = new Planner(site, BUILD);

    var empty = planner.editor(new DigestPrefix(snapshot), new DigestPrefix(registry), Map.of());
    var invalid =
        planner.editor(
            new DigestPrefix(snapshot),
            new DigestPrefix(registry),
            Map.of("broken.ae", "cells broken {".getBytes(StandardCharsets.UTF_8)));

    assertTrue(empty.bound().orElseThrow().elements().isEmpty());
    assertTrue(invalid.bound().isEmpty());
    assertEquals("AE1001", invalid.findings().getFirst().finding().code().text());
    assertTrue(invalid.sources().containsKey("broken.ae"));
    assertEquals(
        List.of(
            "minecraft:air",
            "minecraft:chest",
            "minecraft:dirt",
            "minecraft:grass_block",
            "minecraft:stone"),
        invalid.metadata().orElseThrow().blockIds());
    assertNoPlan();
  }

  @Test
  void facadeQueriesUseCapturedOverlayAndRegistryAfterSyntaxRefusal() throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    String overlay = "cells floor { block = \"minecraft:s";
    var result =
        new Planner(site, BUILD)
            .editor(
                new DigestPrefix(snapshot),
                new DigestPrefix(registry),
                Map.of(
                    "floor.ae", overlay.getBytes(StandardCharsets.UTF_8),
                    "other.ae",
                        "cells other {block=\"minecraft:stone\"}"
                            .getBytes(StandardCharsets.UTF_8)));
    write("floor.ae", "cells changed {}");
    var engine = new Engine(site);

    assertEquals(
        List.of(
            new EditorQuery.Completion(
                "minecraft:stone", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID")),
        engine.editorCompletion(result, "floor.ae", overlay.length()));
    assertEquals(Optional.empty(), engine.editorFormat(result, "floor.ae"));
    assertEquals(
        Optional.of("cells other {\n  block = \"minecraft:stone\"\n}\n"),
        engine.editorFormat(result, "other.ae"));
    assertEquals("cells changed {}", Files.readString(site.resolve("floor.ae")));
    assertFalse(Files.exists(site.resolve("other.ae")));
    assertNoPlan();
  }

  @Test
  void facadeMatchesMixedOverlapFixtureAndItsInputIdentity() throws Exception {
    copyFixture("lowering/base");
    copyFixture("lsp/mixed-overlap");

    var result = facade();
    var bound = result.bound().orElseThrow();
    assertEquals(
        List.of("AE3004", "AE3004"),
        result.findings().stream().map(d -> d.finding().code().text()).toList());
    var first = bound.elements().get(0);
    var second = bound.elements().get(1);
    assertEquals("first", first.name());
    assertEquals(Optional.of(new EditorResult.Box(0, -1, 1, 0, 0, 1)), first.box());
    assertEquals(
        List.of(
            new EditorResult.Cell(0, -1, 1, EditorResult.Role.ADOPT, Optional.empty()),
            new EditorResult.Cell(
                0, 0, 1, EditorResult.Role.WRITE, Optional.of("minecraft:stone"))),
        first.cells().orElseThrow());
    assertEquals("second", second.name());
    assertEquals(Optional.of(new EditorResult.Box(0, 0, 1, 0, 0, 1)), second.box());
    assertEquals(
        List.of(
            new EditorResult.Cell(
                0, 0, 1, EditorResult.Role.WRITE, Optional.of("minecraft:stone"))),
        second.cells().orElseThrow());

    String snapshot =
        ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json";
    String registry =
        ".ae/registry/9e134178abf5e090afd0c2c90c098a7ca2ed5307df56df6b69ba9364ffee5e15.json";
    List<String> kinds =
        List.of("design", "design", "design", "jar", "lock", "registry", "snapshot");
    List<String> paths =
        List.of(
            "mixed.ae",
            "second.ae",
            "site.ae",
            ".ae/components/" + SHAPES_JAR,
            "ae.lock",
            registry,
            snapshot);
    var expected = new java.util.ArrayList<EditorResult.Input>();
    var records = new java.util.ArrayList<String>();
    for (int i = 0; i < paths.size(); i++) {
      String digest =
          Fingerprint.of(Files.readAllBytes(site.resolve(paths.get(i)))).text().substring(7);
      expected.add(new EditorResult.Input(kinds.get(i), paths.get(i), Optional.of(digest)));
      records.add(
          "{\"digest\":\""
              + digest
              + "\",\"kind\":\""
              + kinds.get(i)
              + "\",\"path\":\""
              + paths.get(i)
              + "\"}");
    }
    assertEquals(expected, bound.inputs());
    String identity = "{\"inputs\":[" + String.join(",", records) + "],\"versions\":{}}";
    assertEquals(
        "f10f8d5e5540f3e76eb1fec8af0d706478ccbaa9c479d74cb60bed7907dfb365",
        fingerprint(identity).substring(7));
    assertNoPlan();
  }

  @Test
  void facadeReportsARealDowngradeAsWarning() throws Exception {
    copyFixture("conditions/base");
    copyFixture("plan/downgrade-seam-open");

    var result = facade();

    var warning =
        result.findings().stream()
            .filter(d -> d.finding().code().text().equals("AE4170"))
            .findFirst()
            .orElseThrow();
    assertFalse(warning.finding().code().warning());
    assertEquals(Finding.Standing.WARNING, warning.standing());
    assertTrue(result.bound().isPresent());
    assertNoPlan();
  }

  @Test
  void facadeRetainsOnlyOwnedExtensionContributions() throws Exception {
    copyFixture("lowering/base");
    copyFixture("lowering/owns");

    var elements = facade().bound().orElseThrow().elements();
    var alpha = elements.stream().filter(e -> e.name().equals("alpha")).findFirst().orElseThrow();
    var wall = elements.stream().filter(e -> e.name().equals("wall")).findFirst().orElseThrow();

    assertEquals(
        List.of(
            new EditorResult.Cell(0, -1, 2, EditorResult.Role.CLEAR, Optional.of("minecraft:air")),
            new EditorResult.Cell(
                1, -1, 2, EditorResult.Role.WRITE, Optional.of("minecraft:grass_block")),
            new EditorResult.Cell(6, -1, 2, EditorResult.Role.CLEAR, Optional.of("minecraft:air"))),
        alpha.cells().orElseThrow());
    assertEquals(List.of(), wall.cells().orElseThrow());
    assertNoPlan();
  }

  @Test
  void loweringUsesCapturedNamedDataAfterTheFileChanges() throws Exception {
    copyFixture("lowering/base");
    copyFixture("lowering/data-file");
    DigestPrefix snapshot = storedPrefix(".ae/snapshots");
    DigestPrefix registry = storedPrefix(".ae/registry");
    var stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(new SnapshotStore(site), snapshot, registry))
            .value();
    var inspection = ComponentRegistry.inspect(site);
    var components = ((Outcome.Done<Loaded>) inspection.outcome()).value();
    var libraries = List.copyOf(components.kinds().libraries().keySet());
    var designs = SiteDirectory.captureWithDisk(site, libraries, Map.of());
    var data = SiteDirectory.captureData(site, libraries);
    byte[] original = data.bytes().get("data/tablet.txt");
    write("data/tablet.txt", "b");

    var compiling =
        new Planner.Compiling(
            snapshot,
            stored,
            components,
            OptionalInt.empty(),
            Map.of(),
            Planner.CompileMode.EDITOR,
            EditorProjection.registryInputs(inspection));
    var result = EditorProjection.of(new Planner(site, BUILD).compile(compiling, designs, data));

    assertTrue(
        result
            .inputs()
            .orElseThrow()
            .contains(
                new EditorResult.Input(
                    "data",
                    "data/tablet.txt",
                    Optional.of(Fingerprint.of(original).text().substring(7)))));
    var element = result.bound().orElseThrow().elements().getFirst();
    assertEquals("minecraft:stone", element.cells().orElseThrow().getFirst().block().orElseThrow());
  }

  @Test
  void facadeRetainsAbsentNamedDataWhenBindingRefuses() throws Exception {
    copyFixture("lowering/base");
    copyFixture("lowering/data-file");
    Files.deleteIfExists(site.resolve("data/tablet.txt"));

    var result = facade();

    assertTrue(result.bound().isEmpty());
    assertTrue(result.findings().stream().anyMatch(d -> d.finding().cause() == Cause.MISSING));
    assertTrue(
        result
            .inputs()
            .orElseThrow()
            .contains(new EditorResult.Input("data", "data/tablet.txt", Optional.empty())));
    assertNoPlan();
  }

  @Test
  void facadeKeepsInputEvidenceAtEmptyAndFormRefusedCheckpoints() throws Exception {
    write("site.ae", SITE);
    write("data/unused.txt", "captured");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var engine = new Engine(site);
    var both =
        new EditorInputs(
            Optional.of(new DigestPrefix(snapshot)), Optional.of(new DigestPrefix(registry)));
    var empty = engine.compileForEditor(both, Map.of());
    var refused =
        engine.compileForEditor(
            both,
            Map.of(
                "floor.ae",
                FLOOR
                    .replace("min = [0, 0, 0]", "min = [-1, 0, 0]")
                    .getBytes(StandardCharsets.UTF_8)));

    assertTrue(empty.bound().orElseThrow().elements().isEmpty());
    assertEquals(empty.inputs().orElseThrow(), empty.bound().orElseThrow().inputs());
    assertEquals("AE3001", refused.findings().getFirst().finding().code().text());
    var floor = refused.bound().orElseThrow().elements().getFirst();
    assertEquals("floor", floor.name());
    assertTrue(floor.cells().isEmpty());
    assertEquals(refused.inputs().orElseThrow(), refused.bound().orElseThrow().inputs());
    assertTrue(
        refused
            .inputs()
            .orElseThrow()
            .contains(
                new EditorResult.Input(
                    "data", "data/unused.txt", Optional.of(fingerprint("captured").substring(7)))));
    assertNoPlan();
  }

  @Test
  void nonpublishingCompileUsesExistingAndNewDesignOverlays() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var overlays =
        Map.of(
            "floor.ae",
                FLOOR
                    .replace("minecraft:stone", "minecraft:glass")
                    .getBytes(StandardCharsets.UTF_8),
            "new.ae", "cells broken {".getBytes(StandardCharsets.UTF_8));

    var result =
        (Outcome.Refused<CompiledPlan>)
            new Planner(site, BUILD)
                .compile(new DigestPrefix(snapshot), new DigestPrefix(registry), overlays);

    assertEquals("AE1001", result.findings().getFirst().code().text());
    assertEquals(new Place.Position("new.ae", 1, 15), result.findings().getFirst().place());
    assertEquals(FLOOR, Files.readString(site.resolve("floor.ae")));
    assertFalse(Files.exists(site.resolve("new.ae")));
    assertNoPlan();
  }

  @Test
  void invalidDiskEncodingTakesPrecedenceOverAnOpenBuffer() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", new byte[] {(byte) 0xff});
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var result =
        (Outcome.Refused<CompiledPlan>)
            new Planner(site, BUILD)
                .compile(
                    new DigestPrefix(snapshot),
                    new DigestPrefix(registry),
                    Map.of("floor.ae", FLOOR.getBytes(StandardCharsets.UTF_8)));

    Finding finding = result.findings().getFirst();
    assertEquals("AE1001", finding.code().text());
    assertEquals("invalid_encoding", finding.cause().text());
    assertEquals(new Place.Position("floor.ae", 1, 1), finding.place());
    assertNoPlan();
  }

  @Test
  void overlayFindingsMatchPlanningTheSameEffectiveBytes() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    String overlay = FLOOR.replace("minecraft:stone", "minecraft:glass");
    String added = overlay.replace("floor", "other");

    var editor =
        (Outcome.Done<CompiledPlan>)
            new Planner(site, BUILD)
                .compile(
                    new DigestPrefix(snapshot),
                    new DigestPrefix(registry),
                    Map.of(
                        "floor.ae", overlay.getBytes(StandardCharsets.UTF_8),
                        "new.ae", added.getBytes(StandardCharsets.UTF_8)));
    write("floor.ae", overlay);
    write("new.ae", added);
    Planned disk = planned(plan(snapshot, registry));

    assertEquals(disk.findings(), editor.value().findings());
    assertEquals(disk.planId(), editor.value().files().planId());
  }

  @Test
  void overlayCannotAddAPathThroughASymlinkOrOutsideTheSite() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    Files.createSymbolicLink(site.resolve("linked"), site.getParent());
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    byte[] invalid = "cells broken {".getBytes(StandardCharsets.UTF_8);

    var result =
        (Outcome.Done<CompiledPlan>)
            new Planner(site, BUILD)
                .compile(
                    new DigestPrefix(snapshot),
                    new DigestPrefix(registry),
                    Map.of("../outside.ae", invalid, "linked/new.ae", invalid));

    assertEquals(List.of(), result.value().findings());
    assertNoPlan();
  }

  @Test
  void plansASiteAgainstTheStoredSnapshotAndRegistryAndPublishesTheDirectory() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    var published = planned(outcome);
    assertEquals(".ae/plans/" + published.planId(), published.path());
    Path directory = site.resolve(published.path());
    String manifest = Files.readString(directory.resolve("manifest.json"), StandardCharsets.UTF_8);
    assertTrue(manifest.contains("\"plan_id\":\"" + published.planId() + "\""));
    // info.snapshot is the content hash of the stored snapshot, and the build is the one given.
    assertTrue(manifest.contains("\"snapshot\":\"sha256:" + snapshot + "\""));
    assertTrue(manifest.contains("\"build\":\"" + BUILD + "\""));

    assertArrayEquals(
        Files.readAllBytes(site.resolve(StoredKind.REGISTRY.path(registry))),
        Files.readAllBytes(directory.resolve("registry.json")));

    String owner = "\"owner\":{\"element\":\"floor\",\"role\":\"core:base\"}";
    assertEquals(
        "[{\"at\":[0,0,0],\"from\":{\"block\":\"minecraft:air\",\"properties\":{}},\"kind\":"
            + "\"write\","
            + owner
            + ",\"to\":{\"block\":\"minecraft:stone\",\"properties\":{}}},{\"at\":[1,0,0],"
            + "\"from\":{\"block\":\"minecraft:air\",\"properties\":{}},\"kind\":\"write\","
            + owner
            + ",\"to\":{\"block\":\"minecraft:stone\",\"properties\":{}}}]",
        text(directory.resolve("cells/c.0.0.json")));
    assertTrue(manifest.contains("\"elements\":[\"floor\"],"));
    assertTrue(
        manifest.contains("\"roles\":{\"core:base\":{\"class\":\"body\",\"scoped\":false}}"));
  }

  @Test
  void aSecondRunWritesTheSameDirectoryAndTouchesNothingInIt() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var first = planned(plan(snapshot, registry));
    Files.createDirectories(site.resolve(first.path()).resolve("ir"));
    Files.writeString(
        site.resolve(first.path()).resolve("ir/stage.txt"), "dump", StandardCharsets.UTF_8);

    Outcome<Planned> second = plan(snapshot, registry);

    assertEquals(first, planned(second));
    assertTrue(Files.exists(site.resolve(first.path()).resolve("ir/stage.txt")));
  }

  @Test
  void aLayoutOnlyChangeToAFileKeepsThePlanId() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var before = planned(plan(snapshot, registry));

    write("floor.ae", FLOOR.replace("  box = {", "\tbox   =   {"));
    var after = planned(plan(snapshot, registry));

    assertEquals(before, after);
  }

  @Test
  void aSnapshotThatNoStoredFileStartsWithIsUnknownAndNothingIsCompiledOrWritten()
      throws IOException {
    write("site.ae", "not a site");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan("0000", registry);

    assertEquals(List.of("AE8003 unknown 0000 -"), refusal(outcome));
    assertNoPlan();
  }

  @Test
  void aPrefixThatTwoStoredFilesStartWithIsAmbiguous() throws IOException {
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    String prefix = registry.substring(0, 2);
    write(StoredKind.REGISTRY.directory() + "/" + prefix + "x.json", "{}");

    Outcome<Planned> outcome = plan(snapshot, prefix);

    assertEquals(List.of("AE8003 ambiguous " + prefix + " -"), refusal(outcome));
  }

  @Test
  void aFileThatOnlyHoldsThePrefixOrDoesNotEndInJsonIsNotCountedAsAMatch() throws IOException {
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    String prefix = registry.substring(0, 2);
    write(StoredKind.REGISTRY.directory() + "/x" + prefix + ".json", "{}");
    write(StoredKind.REGISTRY.directory() + "/" + prefix + "x.txt", "{}");

    // The registry is found, so the first finding is the one of the site, which has no site.ae.
    Outcome<Planned> outcome = plan(snapshot, prefix);

    assertEquals(
        "AE2001", ((Outcome.Refused<Planned>) outcome).findings().getFirst().code().text());
  }

  @Test
  void bothStoredFilesAreReportedTogetherWithSnapshotFirst() throws IOException {
    Outcome<Planned> outcome = plan("aaaa", "bbbb");

    assertEquals(List.of("AE8003 unknown aaaa -", "AE8003 unknown bbbb -"), refusal(outcome));
  }

  @Test
  void aStoredFileThatIsNotCanonicalJsonIsRefusedWithItsPathAsPlace() throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    byte[] registry = PlanData.registry().toBytes();
    String digest =
        store(
            StoredKind.REGISTRY,
            (new String(registry, StandardCharsets.UTF_8) + "\n").getBytes(StandardCharsets.UTF_8));

    Outcome<Planned> outcome = plan(snapshot, digest);

    assertEquals(
        List.of("AE8003 not_canonical " + digest + " .ae/registry/" + digest + ".json"),
        refusal(outcome));
    assertNoPlan();
  }

  @Test
  void aStoredFileNotNamedByItsDigestIsMisnamed() throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    write(".ae/registry/00.json", PlanData.registry().toBytes());

    Outcome<Planned> outcome = plan(snapshot, "00");

    assertEquals(List.of("AE8003 misnamed 00 .ae/registry/00.json"), refusal(outcome));
  }

  @Test
  void aRegistryThatDoesNotMatchItsSchemaHasInvalidMembers() throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = store(StoredKind.REGISTRY, "{}".getBytes(StandardCharsets.UTF_8));

    Outcome<Planned> outcome = plan(snapshot, registry);

    assertEquals(
        List.of("AE8003 invalid_members " + registry + " .ae/registry/" + registry + ".json"),
        refusal(outcome));
  }

  @Test
  void aRegistryWhoseDefaultIsNotOneOfItsValuesHasInvalidMembersThoughTheSchemaAccepts()
      throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    String dump =
        "{\"blocks\":{\"minecraft:log\":{\"mod\":\"minecraft\",\"states\":{\"default\":{\"axis\":"
            + "\"w\"},\"properties\":{\"axis\":[\"x\",\"y\"]}},\"traits\":{\"block_entity\":false}}},"
            + "\"game\":\"1.20.1\",\"mods\":{\"minecraft\":\"1.20.1\"}}";
    String registry = store(StoredKind.REGISTRY, dump.getBytes(StandardCharsets.UTF_8));

    Outcome<Planned> outcome = plan(snapshot, registry);

    assertEquals(
        List.of("AE8003 invalid_members " + registry + " .ae/registry/" + registry + ".json"),
        refusal(outcome));
  }

  @Test
  void aSnapshotWhoseChunksAreOutOfOrderHasInvalidChunks() throws IOException {
    write("site.ae", SITE);
    String registry = storeRegistry();
    Path fixture = FIXTURES.resolve("snapshot-store/snapshot-chunk-order/.ae/snapshots");
    String name = StoredNames.first(fixture).getFileName().toString();
    write(".ae/snapshots/" + name, Files.readAllBytes(fixture.resolve(name)));
    String digest = name.substring(0, name.length() - ".json".length());

    Outcome<Planned> outcome = plan(digest, registry);

    assertEquals(
        List.of("AE8003 invalid_chunks " + digest + " .ae/snapshots/" + name), refusal(outcome));
  }

  @Test
  void aSnapshotThatIsNotMembersOfItsSchemaHasInvalidMembers() throws IOException {
    write("site.ae", SITE);
    String registry = storeRegistry();
    String snapshot = store(StoredKind.SNAPSHOT, "[]".getBytes(StandardCharsets.UTF_8));

    Outcome<Planned> outcome = plan(snapshot, registry);

    assertEquals(
        List.of("AE8003 invalid_members " + snapshot + " .ae/snapshots/" + snapshot + ".json"),
        refusal(outcome));
  }

  @Test
  void aSnapshotOfAnotherDimensionThanTheSitesIsPublishedAsABlockingPlanWithNoCells()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:the_nether");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    var published = planned(outcome);
    assertEquals(
        List.of("AE8003 other_dimension " + snapshot + " .ae/snapshots/" + snapshot + ".json"),
        described(published.findings()));
    Path directory = site.resolve(published.path());
    String manifest = Files.readString(directory.resolve("manifest.json"), StandardCharsets.UTF_8);
    assertTrue(manifest.contains("\"blocking\":true"));
    assertTrue(manifest.contains("\"dimension\":\"minecraft:overworld\""));
    assertTrue(manifest.contains("\"snapshot\":\"sha256:" + snapshot));
    assertFalse(Files.exists(directory.resolve("cells")));
    assertEquals("{\"units\":[]}", text(directory.resolve("order.json")));
  }

  @Test
  void aSnapshotOfAnotherDimensionLeavesTheIndexUnreadAndTheManifestWithNoRelease()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    indexOwning(new Position(1, 0, 0), "gate");
    String snapshot = storeSnapshot("minecraft:the_nether");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    // The index records an element the site does not have, but a
    // snapshot of another dimension leaves it unread, so nothing is released.
    assertFalse(manifestOf(published).contains("releases"));
  }

  @Test
  void aFindingOfTheLanguageRefusesThePlanBeforeTheDimensionOfTheSnapshotIsChecked()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", "cells floor {\n");
    String snapshot = storeSnapshot("minecraft:the_nether");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    Finding finding = ((Outcome.Refused<Planned>) outcome).findings().getFirst();
    assertEquals("AE1001", finding.code().text());
    assertNoPlan();
  }

  @Test
  void aFindingOfTheLanguageRefusesThePlanAfterTheStoredFilesAreRead() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", "cells floor {\n");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    Finding finding = ((Outcome.Refused<Planned>) outcome).findings().getFirst();
    assertEquals("AE1001", finding.code().text());
    assertEquals("unexpected_end", finding.cause().text());
    assertEquals(new Place.Position("floor.ae", 2, 1), finding.place());
    assertNoPlan();
  }

  @Test
  void aSiteWithoutASiteFileIsRefusedByTheLanguage() throws IOException {
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    Finding finding = ((Outcome.Refused<Planned>) outcome).findings().getFirst();
    assertEquals("AE2001", finding.code().text());
    assertNoPlan();
  }

  @Test
  void anElementThatCannotBePlannedIsPublishedAsABlockingPlanWithItsFindingAndNoCells()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("minecraft:stone", "minecraft:glass"));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    var published = planned(outcome);
    assertEquals(
        List.of("AE5001 unlisted_block floor floor.ae:1:7"), described(published.findings()));

    Path directory = site.resolve(published.path());
    String manifest = Files.readString(directory.resolve("manifest.json"), StandardCharsets.UTF_8);
    assertTrue(manifest.contains("\"blocking\":true"));
    assertFalse(Files.exists(directory.resolve("cells")));
    assertEquals("{\"units\":[]}", text(directory.resolve("order.json")));
  }

  // Gives the site an index that holds the cell for the element, merged from a done apply of
  // another plan that wrote stone there.
  private void indexOwning(Position at, String element) throws IOException {
    indexOwning(at, element, "minecraft:overworld");
  }

  // Merges a record in the given dimension without requiring snapshot coverage of its cell.
  private void indexOwning(Position at, String element, String dimension) throws IOException {
    String planId = "p-0123456789abcdef";
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    StoredReceipt done =
        IndexSites.done(
            site,
            planId,
            id ->
                new TransactionRequest(
                    planId + ":" + id,
                    dimension,
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(at, air, stone)))));

    IndexSites.merge(
        site, done, IndexSites.plan(planId, new ReceiptStore(site).request(done), element));
  }

  @Test
  void anElementTheSiteNoLongerHasIsReleasedAndItsCellIsPlanned() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    indexOwning(new Position(1, 0, 0), "gate");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    // The site no longer has `gate`, so the plan releases it and the cell it held is no conflict
    var published = planned(outcome);
    assertEquals(List.of(), published.findings());

    Path directory = site.resolve(published.path());
    String manifest = Files.readString(directory.resolve("manifest.json"), StandardCharsets.UTF_8);
    assertTrue(manifest.contains("\"blocking\":false"));
    assertTrue(manifest.contains("\"releases\":[\"gate\"]"), manifest);
    // The index manifest named the receipt that merged gate's record, r-1.
    assertTrue(manifest.contains("\"released_through\":1"), manifest);
    assertTrue(Files.exists(directory.resolve("cells")));
  }

  @Test
  void anElementTheSiteNoLongerHasIsReleasedWhereverItsRecordsAre() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    // The record is in a chunk none of the floor's cells is in.
    indexOwning(new Position(40, 5, 40), "gate");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    // A release is of the element, not of the cells the plan touches.
    assertEquals(List.of(), published.findings());
    assertTrue(manifestOf(published).contains("\"releases\":[\"gate\"]"));
  }

  @Test
  void anAbsentNameHeldOnlyAsAFarCoOwnerIsReleased() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("cells floor", "cells keeper"));
    copyIndexFixture("co-owner-held");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertTrue(manifestOf(published).contains("\"releases\":[\"gone\"]"));
    assertTrue(manifestOf(published).contains("\"released_through\":2"));
  }

  @Test
  void mixedAbsentNamesReleaseExactlyTheLiveOwnersAndCoOwnersInThePlanDimension()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("cells floor", "cells keeper"));
    copyIndexFixture("release-mixed-held");
    byte[] before = Files.readAllBytes(site.resolve("index/manifest.json"));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertTrue(manifestOf(published).contains("\"releases\":[\"coowner\",\"live\"]"));
    assertTrue(manifestOf(published).contains("\"released_through\":2"));
    assertArrayEquals(before, Files.readAllBytes(site.resolve("index/manifest.json")));
  }

  @Test
  void tombstonesDoNotChangeThePlanOrReintroduceReleaseFields() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR.replace("cells floor", "cells footing"));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var control = planned(plan(snapshot, registry));
    copyIndexFixture("merged-index-only");

    var afterRelease = planned(plan(snapshot, registry));
    var repeated = planned(plan(snapshot, registry));

    assertEquals(control.planId(), afterRelease.planId());
    assertEquals(afterRelease.planId(), repeated.planId());
    assertEquals(manifestOf(control), manifestOf(afterRelease));
    assertFalse(manifestOf(afterRelease).contains("releases"));
    assertFalse(manifestOf(afterRelease).contains("released_through"));
  }

  @Test
  void anAbsentTableEntryWithoutRecordsLeavesAnEmptyPlanUnchanged() throws IOException {
    write("site.ae", SITE);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();
    var control = planned(plan(snapshot, registry));
    copyIndexFixture("unmerged");
    byte[] indexBefore = Files.readAllBytes(site.resolve("index/manifest.json"));

    var withHistory = planned(plan(snapshot, registry));

    assertEquals(control.planId(), withHistory.planId());
    assertEquals(manifestOf(control), manifestOf(withHistory));
    assertEquals(List.of(), withHistory.findings());
    assertEquals("{\"units\":[]}", text(site.resolve(withHistory.path()).resolve("order.json")));
    assertArrayEquals(indexBefore, Files.readAllBytes(site.resolve("index/manifest.json")));
  }

  // Keeps the receipt store that vouches for a fixture's captured index manifest.
  private void copyIndexFixture(String name) throws IOException {
    String fixture = "index/" + name;
    copyTree(fixture + "/index", "index");
    String receipts = Files.readString(FIXTURES.resolve(fixture).resolve("receipts.base")).strip();
    copyTree(receipts + "/receipts", "receipts");
  }

  @Test
  void liveRecordsOnlyInAnotherDimensionDoNotReleaseTheName() throws IOException {
    write("site.ae", SITE);
    indexOwning(new Position(40, 5, 40), "gate", "minecraft:the_nether");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertFalse(manifestOf(published).contains("releases"));
    assertFalse(manifestOf(published).contains("released_through"));
  }

  @Test
  void aBrokenFarChunkOfAnotherDimensionIsNotRead() throws IOException {
    write("site.ae", SITE);
    var far = new Position(40, 5, 40);
    indexOwning(far, "gate", "minecraft:the_nether");
    write("index/" + Chunk.of("minecraft:the_nether", far).path(), "broken");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertFalse(manifestOf(published).contains("releases"));
  }

  @Test
  void aMissingFarChunkOfAnotherDimensionIsNotRead() throws IOException {
    write("site.ae", SITE);
    var far = new Position(40, 5, 40);
    indexOwning(far, "gate", "minecraft:the_nether");
    Files.delete(site.resolve("index/" + Chunk.of("minecraft:the_nether", far).path()));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertFalse(manifestOf(published).contains("releases"));
  }

  @Test
  void aCorruptManifestListedFarChunkRefusesBeforePublication() throws IOException {
    write("site.ae", SITE);
    var far = new Position(40, 5, 40);
    indexOwning(far, "gate");
    write("index/" + Chunk.of("minecraft:overworld", far).path(), "broken");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var outcome = plan(snapshot, registry);

    var finding = ((Outcome.Refused<Planned>) outcome).findings().getFirst();
    assertEquals(Code.INDEX, finding.code());
    assertEquals(Cause.FINGERPRINT_MISMATCH, ((Finding.Named) finding).cause());
    assertNoPlan();
  }

  @Test
  void aMissingManifestListedFarChunkRefusesBeforePublication() throws IOException {
    write("site.ae", SITE);
    var far = new Position(40, 5, 40);
    indexOwning(far, "gate");
    Files.delete(site.resolve("index/" + Chunk.of("minecraft:overworld", far).path()));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var outcome = plan(snapshot, registry);

    var finding = ((Outcome.Refused<Planned>) outcome).findings().getFirst();
    assertEquals(Code.INDEX, finding.code());
    assertEquals(Cause.FINGERPRINT_MISMATCH, ((Finding.Named) finding).cause());
    assertNoPlan();
  }

  @Test
  void aFarChunkIsNotReadWhenEveryIndexedNameIsPresent() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    var far = new Position(40, 5, 40);
    indexOwning(far, "floor");
    Files.delete(site.resolve("index/" + Chunk.of("minecraft:overworld", far).path()));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertFalse(manifestOf(published).contains("releases"));
  }

  @Test
  void theReleasesAreInThePlanIdSoTwoIndexesGiveTwoPlans() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var without = planned(plan(snapshot, registry));

    indexOwning(new Position(1, 0, 0), "gate");

    var with = planned(plan(snapshot, registry));

    // The manifest without `releases` is the manifest of a site with no such element.
    assertFalse(manifestOf(without).contains("releases"));
    assertNotEquals(without.planId(), with.planId());
  }

  @Test
  void anElementThatAdoptsACellTheIndexHoldsForAnElementTheSiteNoLongerHasIsPlanned()
      throws IOException {
    write("site.ae", SITE);
    // Every cell of the floor is stone already, so the floor adopts them and writes none.
    write("floor.ae", FLOOR.replace("minecraft:stone\"", "minecraft:stone\"\n  adopt = in_place"));
    indexOwning(new Position(1, 0, 0), "gate");

    var layers =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, PlanData.AIR),
            List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 256 * 15)));
    var stone =
        new Snapshot(
            "minecraft:overworld", 1728000, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(layers));
    String snapshot = store(StoredKind.SNAPSHOT, stone.toBytes());
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    // The adoption of a cell the index holds for an element the site no longer has is no
    // conflict: the plan releases that element.
    var published = planned(outcome);
    assertEquals(List.of(), published.findings());

    String manifest = manifestOf(published);
    assertTrue(manifest.contains("\"blocking\":false"));
    assertTrue(manifest.contains("\"releases\":[\"gate\"]"));
    assertTrue(Files.exists(site.resolve(published.path()).resolve("cells")));
  }

  @Test
  void aCellTheIndexHoldsForAnElementOfTheSiteIsPlanned() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    indexOwning(new Position(1, 0, 0), "floor");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    assertEquals(List.of(), published.findings());
    assertTrue(Files.exists(site.resolve(published.path()).resolve("cells")));
    // The index records only an element the site has, so nothing is released.
    assertFalse(manifestOf(published).contains("releases"));
  }

  @Test
  void aCellTheIndexHoldsForAnExtensionElementOfTheSiteIsPlanned() throws IOException {
    // The site locks the component of the lowering fixtures, whose `pillar` kind sets stone over
    // its body.
    Path base = FIXTURES.resolve("lowering").resolve("base").resolve("site");
    String jar = ".ae/components/" + SHAPES_JAR;
    write("ae.lock", Files.readAllBytes(base.resolve("ae.lock")));
    write(jar, Files.readAllBytes(base.resolve(jar)));
    write("site.ae", SITE.replace("bounds = {", "uses = [\"fixture.shapes\"]\n  bounds = {"));
    write(
        "stub.ae",
        """
        pillar stub {
          base = "minecraft:stone"
          body = {
            min = [0, 0, 0]
            max = [1, 0, 0]
          }
          lift = 0
        }
        """);
    indexOwning(new Position(1, 0, 0), "stub");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(plan(snapshot, registry));

    // The index holds a record for `stub`, an element of the site, so nothing is released and the
    // element is planned, as a `cells` element is.
    assertEquals(List.of(), published.findings());
    assertTrue(Files.exists(site.resolve(published.path()).resolve("cells")));
    assertFalse(manifestOf(published).contains("releases"));
  }

  // Plans the design `shine`, which sets the cell [3, 0, 1] under the role number given, over an
  // index whose live records for that cell are `doorway` under `core:base` and `paint` under the
  // scoped role `shapes:glaze`, where `paint` is an element the site still has.
  private Planned planShineUnderRole(int role) throws IOException {
    layShineUnderRole(role);

    return planned(
        new Planner(site, BUILD).plan(storedPrefix(".ae/snapshots"), storedPrefix(".ae/registry")));
  }

  // Lays out the site, receipts and index of `planShineUnderRole`.
  private void layShineUnderRole(int role) throws IOException {
    copyFixture("lowering/base");
    copyFixture("plan/blocking-claimed");
    copyTree("receipt/doorway-twice-claimed/receipts", "receipts");
    copyTree("index/merged-claim/index", "index");
    Path design = site.resolve("claim.ae");
    write("claim.ae", Files.readString(design).replace("role = 1", "role = " + role));
  }

  // The runs of the element `shine` in the design cells of an editor compile of that site.
  private List<DesignCells.Owned> shineRuns() throws IOException {
    var result =
        new Planner(site, BUILD)
            .editor(storedPrefix(".ae/snapshots"), storedPrefix(".ae/registry"), Map.of());

    return result.bound().orElseThrow().design().orElseThrow().get().runs().stream()
        .filter(run -> run instanceof DesignCells.Owned owned && owned.owner().equals("shine"))
        .map(run -> (DesignCells.Owned) run)
        .toList();
  }

  @Test
  void anElementTheIndexClaimsIsHeldInTheDesignCellsOfAnEditorCompileAndTheOtherIsNot()
      throws IOException {
    layShineUnderRole(1);
    List<DesignCells.Owned> claimed = shineRuns();
    layShineUnderRole(0);
    List<DesignCells.Owned> free = shineRuns();

    assertEquals(1, claimed.size());
    assertTrue(claimed.getFirst().held());
    assertEquals(1, free.size());
    assertFalse(free.getFirst().held());
  }

  private void copyTree(String fixture, String directory) throws IOException {
    Path source = FIXTURES.resolve(fixture);
    try (var files = Files.walk(source)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        write(directory + "/" + source.relativize(file), Files.readAllBytes(file));
      }
    }
  }

  @Test
  void aScopedCellPlannedOverALiveScopedClaimOfAnotherElementIsClaimed() throws IOException {
    var published = planShineUnderRole(1);

    assertEquals(List.of("AE5001 claimed shine claim.ae:1:7"), described(published.findings()));
  }

  @Test
  void anUnscopedCellPlannedOverALiveScopedClaimIsNotClaimed() throws IOException {
    // Only a cell of a scoped role claims; `shapes:body` is not scoped.
    var published = planShineUnderRole(0);

    assertEquals(List.of(), described(published.findings()));
  }

  @Test
  void aCellOfTheRoleOfTheLiveScopedClaimIsNotClaimed() throws IOException {
    // The claim is by role, so a cell of the live record's own role is no other claim on it.
    var published = planShineUnderRole(6);

    assertEquals(List.of(), described(published.findings()));
  }

  @Test
  void aReceiptStoreTheReaderRefusesRefusesThePlanAndWritesNothing() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    write("receipts/notes.txt", "");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    // The plan reads the index with the store's receipts, so it cannot plan without them
    assertEquals(
        List.of("AE6008 wrong_files receipts/notes.txt is not a receipt directory receipts"),
        refusal(outcome));
    assertNoPlan();
  }

  @Test
  void anIndexTheReaderRefusesRefusesThePlanAndWritesNothing() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    write(".ae/index/pending.json", "{}");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    Outcome<Planned> outcome = plan(snapshot, registry);

    // A change half made leaves no cell's owner known.
    assertEquals(
        List.of("AE5003 pending a change to the index is pending .ae/index/pending.json"),
        refusal(outcome));
    assertNoPlan();
  }

  @Test
  void indexRefusalKeepsTheEditorsPlacementEvidenceWithoutCallingReports() throws IOException {
    copyFixture("reports/base");
    copyFixture("plan/report-throws");
    write(".ae/index/pending.json", "{}");
    var snapshot = storedPrefix(".ae/snapshots");
    var registry = storedPrefix(".ae/registry");
    var planner = new Planner(site, BUILD);
    var expected =
        List.of("AE5003 pending a change to the index is pending .ae/index/pending.json");

    // The report contributor throws if called. The index refusal must take precedence.
    assertEquals(expected, refusal(planner.plan(snapshot, registry)));
    var editor = planner.editor(snapshot, registry, Map.of());

    assertEquals(
        expected,
        described(editor.findings().stream().map(EditorResult.Diagnostic::finding).toList()));
    var bound = editor.bound().orElseThrow();
    var boom = bound.elements().getFirst();
    assertEquals("boom", boom.name());
    assertEquals(1, boom.cells().orElseThrow().size());
    var design = bound.design().orElseThrow();
    assertFalse(design.isWorkedOut());
    assertEquals(
        List.of(
            new DesignCells.Owned(
                2,
                0,
                2,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "boom",
                false,
                false)),
        design.get().runs());
    assertNoPlan();
  }

  @Test
  void aNewerSnapshotOfTheSameWorldRepublishesThePlanAndKeepsTheInfoOfTheFirstRun()
      throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String registry = storeRegistry();
    String first = storeSnapshot("minecraft:overworld", 1728000);

    var before = planned(plan(first, registry));
    Path manifest = site.resolve(before.path()).resolve("manifest.json");
    byte[] stored = Files.readAllBytes(manifest);

    String newer = storeSnapshot("minecraft:overworld", 1728020);
    var after = planned(plan(newer.substring(0, 8), registry));

    // The plan id leaves out `info`, so two snapshots of an unchanged world give one
    // plan, and the directory is immutable, so it still says which snapshot it came from.
    assertEquals(before.planId(), after.planId());
    assertEquals(before.path(), after.path());
    assertEquals(before.findings(), after.findings());
    var firstDigest = new Fingerprint("sha256:" + first);
    var newerDigest = new Fingerprint("sha256:" + newer);
    assertEquals(
        Optional.of(new Planned.Publication(firstDigest, firstDigest)), before.publication());
    assertEquals(
        Optional.of(new Planned.Publication(newerDigest, firstDigest)), after.publication());
    assertArrayEquals(stored, Files.readAllBytes(manifest));
    assertTrue(
        new String(stored, StandardCharsets.UTF_8).contains("\"snapshot\":\"sha256:" + first));
  }

  @Test
  void aPlanResultConstructedWithoutSnapshotEvidenceHasNoPublicationDetails() {
    String id = "p-0123456789abcdef";
    String path = ".ae/plans/" + id;

    var result = new Planned(id, path, List.of());

    assertEquals(id, result.planId());
    assertEquals(path, result.path());
    assertTrue(result.findings().isEmpty());
    assertTrue(result.publication().isEmpty());
  }

  @Test
  void readingAndReusingAPlanReportTheSameFirstInvalidInfoMember() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String registry = storeRegistry();
    String snapshot = storeSnapshot("minecraft:overworld");
    Planned first = planned(plan(snapshot, registry));
    Path manifest = site.resolve(first.path()).resolve(PlanFiles.MANIFEST);
    Files.writeString(
        manifest,
        Files.readString(manifest)
            .replace(BUILD, "invalid build")
            .replace("sha256:" + snapshot, "invalid snapshot"));

    var refused = assertInstanceOf(Reading.Refused.class, PlanReader.read(site, first.planId()));
    assertEquals(Cause.INVALID_MEMBERS, refused.refusal().cause());
    assertEquals("manifest.json /info/snapshot must be a fingerprint", refused.refusal().reason());
    var fault = assertThrows(EngineFault.class, () -> plan(snapshot, registry));
    assertEquals(refused.refusal(), assertInstanceOf(Abort.class, fault.getCause()).refusal());
  }

  @Test
  void anotherEngineBuildRepublishesThePlanAndKeepsTheInfoOfTheFirstRun() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var before = planned(plan(BUILD, snapshot, registry));
    Path manifest = site.resolve(before.path()).resolve("manifest.json");
    byte[] stored = Files.readAllBytes(manifest);

    Outcome<Planned> after = plan(Fingerprint.of(new byte[] {1}).text(), snapshot, registry);

    assertEquals(before, planned(after));
    assertArrayEquals(stored, Files.readAllBytes(manifest));
  }

  @Test
  void theChunkOfEveryCellComesFromTheSnapshotsOwnBoxNotFromTheFirstChunk() throws IOException {
    write(
        "site.ae",
        SITE.replace("min = [0, 0, 0]", "min = [-16, 0, 0]")
            .replace("max = [15, 15, 15]", "max = [31, 15, 15]"));
    write(
        "floor.ae",
        FLOOR
            .replace("min = [0, 0, 0]", "min = [-1, 0, 0]")
            .replace("max = [1, 0, 0]", "max = [16, 0, 0]"));

    var snapshot =
        new Snapshot(
            "minecraft:overworld",
            1,
            0,
            16,
            new Snapshot.Area(-1, 0, 3, 1),
            List.of(
                PlanData.air(-1, 0, 16),
                PlanData.air(0, 0, 16),
                new SnapshotChunk.Ok(
                    new ChunkPos(1, 0),
                    List.of(PlanData.AIR),
                    List.of(new SnapshotChunk.Run(0, 4096)))));
    String digest = store(StoredKind.SNAPSHOT, snapshot.toBytes());
    String registry = storeRegistry();

    var published = planned(plan(digest, registry));

    try (Stream<Path> cells = Files.list(site.resolve(published.path()).resolve("cells"))) {
      assertEquals(
          List.of("c.-1.0.json", "c.0.0.json", "c.1.0.json"),
          cells.map(path -> path.getFileName().toString()).sorted().toList());
    }
  }

  private Outcome<Planned> stagedPlan(String snapshot, String registry, int cells)
      throws IOException {
    return new Planner(site, BUILD)
        .plan(new DigestPrefix(snapshot), new DigestPrefix(registry), cells);
  }

  private String manifestOf(Planned published) throws IOException {
    return Files.readString(
        site.resolve(published.path()).resolve("manifest.json"), StandardCharsets.UTF_8);
  }

  private String stagesOf(Planned published) throws IOException {
    return Files.readString(
        site.resolve(published.path()).resolve("stages.json"), StandardCharsets.UTF_8);
  }

  @Test
  void aPlanMadeWithStageHasStagesJsonAndThePlanIdNamesIt() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var whole = planned(plan(snapshot, registry));

    var one = planned(stagedPlan(snapshot, registry, 1));
    var two = planned(stagedPlan(snapshot, registry, 2));

    // The floor is two units of a cell each.
    assertFalse(Files.exists(site.resolve(whole.path()).resolve("stages.json")));
    assertEquals("{\"max_cells\":1,\"stages\":[1,1]}", stagesOf(one));
    assertEquals("{\"max_cells\":2,\"stages\":[2]}", stagesOf(two));
    // `--stage` only splits the units: every other file is the plan without it, and the manifest
    // fingerprints `stages.json`, so the three plans have three ids.
    for (String file : List.of("registry.json", "order.json", "cells/c.0.0.json")) {
      byte[] unstaged = Files.readAllBytes(site.resolve(whole.path()).resolve(file));
      assertArrayEquals(unstaged, Files.readAllBytes(site.resolve(one.path()).resolve(file)));
      assertArrayEquals(unstaged, Files.readAllBytes(site.resolve(two.path()).resolve(file)));
    }

    assertTrue(
        manifestOf(one).contains("\"stages.json\":\"" + fingerprint(stagesOf(one)) + "\""),
        manifestOf(one));
    assertFalse(manifestOf(whole).contains("stages.json"), manifestOf(whole));
    assertEquals(3, Stream.of(whole.planId(), one.planId(), two.planId()).distinct().count());
  }

  @Test
  void anOriginalSandColumnIsRemovedFromTheTopDownAcrossStages() throws IOException {
    String snapshot = gravitySnapshot();
    String registry = gravityRegistry();
    gravitySite(65);
    installIncidentPack();
    gravityCell("floor", 62, 62, "sand");
    gravityCell("pool", 63, 64, "water");
    gravityCell("cap", 65, 65, "air");

    var published = planned(stagedPlan(snapshot, registry, 1));

    assertEquals(List.of(), published.findings());
    assertEquals("{\"max_cells\":1,\"stages\":[1,1,1,1]}", stagesOf(published));
    assertEquals(
        "{\"units\":[[[96,62,87]],[[96,65,87]],[[96,64,87]],[[96,63,87]]]}",
        Files.readString(
            site.resolve(published.path()).resolve("order.json"), StandardCharsets.UTF_8));
  }

  @Test
  void eachVanillaFallingKindIsReplacedWithWaterBeforeItsSupportIsClearedInTheNextStage()
      throws IOException {
    Path pack = Path.of("..", "packs", "vanilla-1.20.1");
    List<String> falling =
        Files.readAllLines(pack.resolve("source.txt"), StandardCharsets.UTF_8).stream()
            .filter(line -> line.startsWith("falls "))
            .map(line -> line.substring("falls ".length()))
            .toList();
    assertFalse(falling.isEmpty(), "the vanilla pack declares no falling kinds");

    byte[] dump = Files.readAllBytes(pack.resolve("registry-1.20.1.json"));
    Registry registry = ((Parsed.Accepted<Registry>) Registry.read(dump)).value();
    String storedRegistry = store(StoredKind.REGISTRY, dump);
    gravitySite(65);
    installVanillaPack(pack);
    gravityCell("cut", 64, 64, "air");
    gravityCell("pool", 65, 65, "water");

    for (String block : falling) {
      var original = new Content.Plain(block, registry.blocks().get(block).states().defaults());
      String snapshot = supportedFallingBlock(original);

      var published = planned(stagedPlan(snapshot, storedRegistry, 1));

      assertEquals(List.of(), published.findings(), block);
      assertEquals("{\"max_cells\":1,\"stages\":[1,1]}", stagesOf(published), block);
      assertEquals(
          "{\"units\":[[[96,65,87]],[[96,64,87]]]}",
          Files.readString(
              site.resolve(published.path()).resolve("order.json"), StandardCharsets.UTF_8),
          block);
    }
  }

  // Use the current pack, not the frozen copy used by the incident fixture.
  private void installVanillaPack(Path pack) throws IOException {
    byte[] jar = Files.readAllBytes(pack.resolve("vanilla-1.20.1.jar"));
    Fingerprint digest = Fingerprint.of(jar);
    write(".ae/components/" + digest.digits() + ".jar", jar);
    write(
        "ae.lock",
        """
        {"components":{"vanilla_1_20_1":"%s"},"libraries":{}}
        """
            .formatted(digest.text()));
  }

  // The original block sits on four solid layers. Its neighbor keeps the finished water
  // connected to the ground once the cell directly below it has been cleared.
  private String supportedFallingBlock(Content original) throws IOException {
    var sandstone = new Content.Plain("minecraft:sandstone", Map.of());
    long layer = 16L * 16;
    int column = (87 % 16) * 16 + 96 % 16;
    int minY = 61;
    int height = 16;

    var runs =
        List.of(
            new SnapshotChunk.Run(0, 4 * layer),
            new SnapshotChunk.Run(1, column),
            new SnapshotChunk.Run(2, 1),
            new SnapshotChunk.Run(0, 1),
            new SnapshotChunk.Run(1, (height - 4) * layer - column - 2));
    var chunk =
        new SnapshotChunk.Ok(new ChunkPos(6, 5), List.of(sandstone, PlanData.AIR, original), runs);
    var captured =
        new Snapshot(
            "minecraft:overworld", 1, minY, height, new Snapshot.Area(6, 5, 1, 1), List.of(chunk));
    return store(StoredKind.SNAPSHOT, captured.toBytes());
  }

  @Test
  void aClearThatStrandsOriginalSandOutsideTheSiteIsRefusedAtItsElement() throws IOException {
    String snapshot = gravitySnapshot();
    String registry = gravityRegistry();
    gravitySite(63);
    installIncidentPack();
    gravityCell("cut", 63, 63, "air");

    Outcome<Planned> outcome = plan(snapshot, registry);

    var place = new Place.Position("cut.ae", 1, 7);
    var finding =
        new Finding.Named(Code.ORIGINAL_GRAVITY_ORDER, Cause.FALLING_REMAINS, place, "cut");
    assertEquals(List.of(finding), ((Outcome.Refused<Planned>) outcome).findings());
    assertNoPlan();
  }

  // The vanilla pack fixture declares which captured blocks can fall.
  private void installIncidentPack() throws IOException {
    Path vanilla = FIXTURES.resolve("plan-directory/vanilla-lines");
    write("ae.lock", Files.readAllBytes(vanilla.resolve("ae.lock")));
    try (var jars = Files.list(vanilla.resolve(".ae/components"))) {
      for (Path jar : jars.toList()) {
        write(".ae/components/" + jar.getFileName(), Files.readAllBytes(jar));
      }
    }
  }

  private void gravitySite(int top) throws IOException {
    write(
        "site.ae",
        """
        site pond {
          language = 1
          dimension = "minecraft:overworld"
          bounds = {
            min = [96, 62, 87]
            max = [96, %d, 87]
          }
        }
        """
            .formatted(top));
  }

  // The exact captured column and two solid layers beneath it, stored as one chunk.
  private String gravitySnapshot() throws IOException {
    var sandstone = new Content.Plain("minecraft:sandstone", Map.of());
    var sand = new Content.Plain("minecraft:sand", Map.of());
    long layer = 16L * 16;
    int minY = 61;
    int height = 16;
    int column = (87 % 16) * 16 + 96 % 16;

    var runs = new ArrayList<SnapshotChunk.Run>();
    long cursor = 2L * layer;
    runs.add(new SnapshotChunk.Run(0, cursor));
    for (int y = 63; y <= 65; y++) {
      long at = (y - minY) * layer + column;
      runs.add(new SnapshotChunk.Run(1, at - cursor));
      runs.add(new SnapshotChunk.Run(2, 1));
      cursor = at + 1;
    }

    runs.add(new SnapshotChunk.Run(1, height * layer - cursor));
    var chunk =
        new SnapshotChunk.Ok(new ChunkPos(6, 5), List.of(sandstone, PlanData.AIR, sand), runs);
    var captured =
        new Snapshot(
            "minecraft:overworld", 1, minY, height, new Snapshot.Area(6, 5, 1, 1), List.of(chunk));
    return store(StoredKind.SNAPSHOT, captured.toBytes());
  }

  private String gravityRegistry() throws IOException {
    var states = new Registry.States(Map.of(), Map.of());
    var blocks = new TreeMap<>(PlanData.registry().blocks());
    for (String block : List.of("minecraft:sandstone", "minecraft:sand", "minecraft:water")) {
      blocks.put(block, RegistryFixtures.family(states));
    }
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    return store(StoredKind.REGISTRY, registry.toBytes());
  }

  private void gravityCell(String name, int y1, int y2, String block) throws IOException {
    write(
        name + ".ae",
        """
        cells %s {
          box = {
            min = [96, %d, 87]
            max = [96, %d, 87]
          }
          block = "minecraft:%s"
        }
        """
            .formatted(name, y1, y2, block));
  }

  @Test
  void aPlanThatBlocksIsSplitAllTheSame() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);
    write(
        "glass.ae",
        FLOOR
            .replace("floor", "glass")
            .replace("min = [0, 0, 0]", "min = [5, 0, 0]")
            .replace("max = [1, 0, 0]", "max = [6, 0, 0]")
            .replace("minecraft:stone", "minecraft:glass"));
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    var published = planned(stagedPlan(snapshot, registry, 1));

    // The glass element is unlisted and gets no cells; the floor's two units are the stages.
    assertEquals(1, published.findings().size());
    assertEquals("{\"max_cells\":1,\"stages\":[1,1]}", stagesOf(published));
  }

  @Test
  void aUnitOfMoreCellsThanStageRefusesThePlanAndWritesNothing() throws IOException {
    write("site.ae", SITE);
    write(
        "tuft.ae",
        """
        cells tuft {
          box = {
            min = [0, 1, 0]
            max = [0, 2, 0]
          }
          block = "minecraft:tall_grass"
        }
        """);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());

    // Tall grass is two cells written in one tick, so `--stage 1` fits no stage.
    Outcome<Planned> refused = stagedPlan(snapshot, registry, 1);

    assertEquals(List.of("AE5260 unit_cells 1 -"), refusal(refused));
    assertEquals(
        List.of(new Finding.Named(Code.PLAN_STAGE, Cause.UNIT_CELLS, Place.NONE, "1")),
        ((Outcome.Refused<Planned>) refused).findings());
    assertNoPlan();
    assertFalse(Files.exists(site.resolve(".ae/protections.json")));

    // `--stage 2` holds it, as a stage of its own.
    var published = planned(stagedPlan(snapshot, registry, 2));

    assertEquals("{\"max_cells\":2,\"stages\":[1]}", stagesOf(published));
  }

  @Test
  void aSolveAnElementWaitsForRefusesThePlanBeforeTheStageSplitCould() throws Exception {
    write("site.ae", SITE.replace("bounds = {", "uses = [\"fixture.test\"]\n  bounds = {"));
    write("route.ae", "route route {}\n");
    write(
        "tuft.ae",
        """
        cells tuft {
          box = {
            min = [0, 1, 0]
            max = [0, 2, 0]
          }
          block = "minecraft:tall_grass"
        }
        """);
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());

    // Tall grass is two cells written in one tick, which `--stage 1` alone would refuse with
    // `AE5260`; the plan waits for the solve first, staged or not.
    for (OptionalInt stage : List.of(OptionalInt.of(1), OptionalInt.empty())) {
      List<Finding> findings =
          waitingForSolve(planCompile(snapshot, registry, withUnsolvedRoute(NO_COMPONENTS), stage));

      // The tuft's own cell finding comes with it, in its normal place.
      assertEquals(
          List.of("AE3005 absent route route.ae:1:7", "AE4090 newly_floating tuft tuft.ae:1:7"),
          described(findings),
          stage.toString());
    }
    assertNoPlan();
  }

  @Test
  void aSolveAnElementWaitsForRefusesThePlanBeforeTheIndexReaderCould() throws Exception {
    write("site.ae", SITE.replace("bounds = {", "uses = [\"fixture.test\"]\n  bounds = {"));
    write("route.ae", "route route {}\n");
    write("floor.ae", FLOOR.replace(", 0, 0]", ", 1, 0]"));
    // A change half made, which alone refuses the plan with `AE5003 pending`.
    write(".ae/index/pending.json", "{}");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    List<Finding> findings =
        waitingForSolve(
            planCompile(snapshot, registry, withUnsolvedRoute(NO_COMPONENTS), OptionalInt.empty()));

    assertEquals(
        List.of("AE4090 newly_floating floor floor.ae:1:7", "AE3005 absent route route.ae:1:7"),
        described(findings));
    assertNoPlan();
  }

  @Test
  void aSolveAnElementWaitsForRefusesThePlanBeforeTheWriteOrderCould() throws Exception {
    String snapshot = gravitySnapshot();
    String registry = gravityRegistry();
    write(
        "site.ae",
        """
        site pond {
          language = 1
          dimension = "minecraft:overworld"
          uses = ["fixture.test"]
          bounds = {
            min = [96, 62, 87]
            max = [96, 63, 87]
          }
        }
        """);
    installIncidentPack();
    // Clearing the cell under the original sand alone refuses the plan with its write order.
    gravityCell("cut", 63, 63, "air");
    write("route.ae", "route route {}\n");
    var pack = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();

    List<Finding> findings =
        waitingForSolve(
            planCompile(snapshot, registry, withUnsolvedRoute(pack), OptionalInt.empty()));

    // The cut's own cell findings stay, in their normal order; the write order adds none.
    assertEquals(
        List.of(
            "AE4090 newly_floating cut cut.ae:1:7",
            "AE4160 falling cut cut.ae:1:7",
            "AE3005 absent route route.ae:1:7"),
        described(findings));
    assertNoPlan();
  }

  @Test
  void onlyTheExactMissingSolutionReasonWaitsForASolve() throws Exception {
    write("site.ae", SITE.replace("bounds = {", "uses = [\"fixture.test\"]\n  bounds = {"));
    write("route.ae", "route route {}\n");
    String snapshot = storeSnapshot("minecraft:overworld");
    String registry = storeRegistry();

    // The element has an absent solved member, but a reason that only starts with the exact one
    // is an ordinary refusal: an error in a plan that is published and blocks.
    var outcome =
        planCompile(
            snapshot,
            registry,
            withRoute(NO_COMPONENTS, "missing_solution for route"),
            OptionalInt.empty());

    List<Finding> findings =
        assertInstanceOf(Outcome.Done.class, outcome).value() instanceof CompiledPlan built
            ? built.findings()
            : List.of();
    assertEquals(List.of("AE3003 refused route route.ae:1:7"), described(findings));
    assertFalse(findings.getFirst().pending());
  }

  /// A load with no component.
  private static final Loaded NO_COMPONENTS =
      new Loaded(
          List.of(),
          List.of(),
          List.of(),
          Conditions.NONE,
          List.of(),
          List.of(),
          Map.of(),
          Map.of(),
          Map.of(),
          Optional.empty(),
          Map.of());

  /// The load with a `route` kind of `fixture.test` added, whose lowerer refuses every element for
  /// a missing solve, as a lowerer does for an element that was never solved.
  private static Loaded withUnsolvedRoute(Loaded load) {
    return withRoute(load, "missing_solution");
  }

  /// The load with a `route` kind of `fixture.test` added, with one solved member, whose lowerer
  /// refuses every element with the reason given.
  private static Loaded withRoute(Loaded load, String refusal) {
    var route =
        new Registration(
            "route",
            "fixture.test",
            List.of(Member.solvedDataFile(new Name("solved"))),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> {
              throw new LoweringRefusal(refusal);
            }),
            new TreeMap<>());
    var registrations = new ArrayList<>(load.registrations());
    registrations.add(route);
    var components = new ArrayList<>(load.components());
    components.add("fixture.test");
    return new Loaded(
        registrations,
        components,
        load.families(),
        load.conditions(),
        load.rules(),
        load.reports(),
        load.roles(),
        load.settings(),
        load.libraries(),
        load.lockBytes(),
        load.jarBytes());
  }

  /// Compiles the site for a plan with the components, as `ae plan` does, made with `--stage` when
  /// a stage is given.
  private Outcome<CompiledPlan> planCompile(
      String snapshot, String registry, Loaded components, OptionalInt stage) throws Exception {
    var snapshotName = new DigestPrefix(snapshot);
    var stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(
                    new SnapshotStore(site), snapshotName, new DigestPrefix(registry)))
            .value();
    var compiling =
        new Planner.Compiling(
            snapshotName, stored, components, stage, Map.of(), Planner.CompileMode.PLAN, List.of());
    var designs = SiteDirectory.captureWithDisk(site, List.of(), Map.of());
    return new Planner(site, BUILD)
        .compile(compiling, designs, SiteDirectory.captureData(site, List.of()))
        .outcome();
  }

  /// The findings of a plan refused because an element waits for a solve, one of them its pending
  /// root.
  private static List<Finding> waitingForSolve(Outcome<CompiledPlan> outcome) {
    assertInstanceOf(Outcome.Refused.class, outcome);
    List<Finding> findings = ((Outcome.Refused<CompiledPlan>) outcome).findings();
    assertTrue(findings.stream().anyMatch(Finding::pendingSolve), findings.toString());
    return findings;
  }
}
