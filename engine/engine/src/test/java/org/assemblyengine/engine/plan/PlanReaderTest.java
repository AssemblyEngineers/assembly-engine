package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the plan reader: a plan `ae plan` wrote is accepted, and a plan is refused at the first
/// stage of the contract's flowchart it fails. A plan that breaks a later stage is made by changing
/// a file and sealing the manifest again, since a plan's fingerprints and id would otherwise stop
/// it at an earlier stage. It covers `downgrades.json` held to its schema and order, and the clear
/// and confirm cells as the schema and the order file admit them, with the `conflict` cells and
/// `co_owners` of a plan of elements that set one cell.
class PlanReaderTest {
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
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
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String NO_OWNER = "null";
  private static final String BASE = "{\"class\":\"body\",\"scoped\":false}";
  private static final String BOX = "{\"max\":[7,3,7],\"min\":[0,0,0]}";

  @TempDir Path site;

  private String planId;

  @BeforeEach
  void planTheFloor() throws IOException {
    write("site.ae", SITE);
    write("floor.ae", FLOOR);

    planId = plan(FLOOR);
  }

  private void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  // Plans the site with the floor file given, against a snapshot of air and the test registry.
  private String plan(String floor) throws IOException {
    return plan(floor, PlanData.registry());
  }

  // Plans the site with the floor file given, against a snapshot of air and the registry given.
  private String plan(String floor, Registry registry) throws IOException {
    write("floor.ae", floor);

    var snapshot =
        new Snapshot(
            "minecraft:overworld",
            1728000,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    String snapshotDigest = store(StoredKind.SNAPSHOT, snapshot.toBytes());
    String registryDigest = store(StoredKind.REGISTRY, registry.toBytes());

    var outcome =
        new Planner(site, BUILD)
            .plan(new DigestPrefix(snapshotDigest), new DigestPrefix(registryDigest));

    return ((Outcome.Done<Planned>) outcome).value().planId();
  }

  private String store(StoredKind kind, byte[] bytes) throws IOException {
    String digest = StoreReader.digest(bytes);
    Path file = site.resolve(kind.path(digest));
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);

    return digest;
  }

  private Path planDirectory(String id) {
    return site.resolve(".ae/plans").resolve(id);
  }

  private Object read(String id) throws IOException {
    return switch (PlanReader.read(site, id)) {
      case org.assemblyengine.engine.reader.Reading.Accepted(var value) -> value;
      case org.assemblyengine.engine.reader.Reading.Refused(var refusal) -> refusal;
    };
  }

  private TestRefusal refusal(String id) throws IOException {
    var refusal = assertInstanceOf(org.assemblyengine.engine.reader.Refusal.class, read(id));
    var stage =
        java.util.Arrays.stream(PlanReading.Stage.values())
            .filter(each -> each.cause() == refusal.cause())
            .findFirst()
            .orElseThrow();

    return new TestRefusal(stage, refusal.reason());
  }

  /// The stage and reason corresponding to the reader's refusal.
  private record TestRefusal(PlanReading.Stage stage, String reason) {}

  @Test
  void nonCanonicalFileRefusalCarriesPlanContext() throws IOException {
    Files.writeString(planDirectory(planId).resolve("order.json"), "{ }", StandardCharsets.UTF_8);

    var refusal = assertInstanceOf(org.assemblyengine.engine.reader.Refusal.class, read(planId));

    assertEquals(PlanReading.Stage.FILES.cause(), refusal.cause());
    assertEquals("order.json is not canonical JSON", refusal.reason());
    assertTrue(refusal.file().isEmpty());
  }

  // Rewrites a file of the plan from the bytes given, seals the manifest around it and moves the
  // plan to the directory its new id names.
  private String reseal(String path, String contents) throws IOException {
    return reseal(path, contents, Map.of());
  }

  // Sets members of the manifest to the canonical JSON given, seals it and moves the plan to the
  // directory its new id names.
  private String resealManifest(Map<String, String> members) throws IOException {
    return reseal(null, null, members);
  }

  // Rewrites a file, unless the path is null, and members of the manifest, then seals the manifest.
  private String reseal(String path, String contents, Map<String, String> members)
      throws IOException {
    Path directory = planDirectory(planId);
    var manifest = (JsonObject) canonical(Files.readAllBytes(directory.resolve("manifest.json")));
    byte[] bytes = path == null ? null : contents.getBytes(StandardCharsets.UTF_8);
    var files = new LinkedHashMap<>(((JsonObject) manifest.members().get("files")).members());

    if (path != null) {
      files.put(path, new JsonString(Fingerprint.of(bytes).text()));
    }

    var identity = new LinkedHashMap<>(manifest.members());
    members.forEach(
        (name, json) -> identity.put(name, canonical(json.getBytes(StandardCharsets.UTF_8))));
    identity.put("files", new JsonObject(files));
    identity.remove("info");
    identity.remove("plan_id");

    String print = Fingerprint.of(new JsonObject(identity)).text();
    String id = "p-" + print.substring("sha256:".length(), "sha256:".length() + 16);
    var sealed = new LinkedHashMap<>(identity);
    sealed.put("plan_id", new JsonString(id));
    sealed.put("info", manifest.members().get("info"));

    Path target = planDirectory(id);
    Files.createDirectories(target.resolve("cells"));
    try (Stream<Path> held = Files.walk(directory)) {
      for (Path file : held.filter(Files::isRegularFile).toList()) {
        Path name = directory.relativize(file);
        if (!name.toString().equals("manifest.json")) {
          Files.createDirectories(target.resolve(name).getParent());
          Files.copy(file, target.resolve(name), StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }

    Files.write(target.resolve("manifest.json"), CanonicalJson.write(new JsonObject(sealed)));

    if (path != null) {
      Files.createDirectories(target.resolve(path).getParent());
      Files.write(target.resolve(path), bytes);
    }

    return id;
  }

  private static JsonValue canonical(byte[] bytes) {
    return assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes)).value();
  }

  // A write cell of air to stone at a position, which the floor owns under `core:base`.
  private static String cell(String at) {
    return cell(at, "{\"element\":\"floor\",\"role\":\"core:base\"}");
  }

  // A write cell of air to stone at a position, with the owner given as canonical JSON.
  private static String cell(String at, String owner) {
    return "{\"at\":"
        + at
        + ",\"from\":"
        + AIR
        + ",\"kind\":\"write\",\"owner\":"
        + owner
        + ",\"to\":"
        + STONE
        + "}";
  }

  // The floor's two cells, the first with the owner given.
  private static String cells(String firstOwner) {
    return "[" + cell("[0,0,0]", firstOwner) + "," + cell("[1,0,0]") + "]";
  }

  @Test
  void acceptsAPlanAndGivesItsCellsAsTransactionCellsInWriteOrder() throws IOException {
    Object reading = read(planId);

    var accepted = assertInstanceOf(PlanReading.Accepted.class, reading);
    assertEquals(planId, accepted.planId());
    assertEquals("minecraft:overworld", accepted.dimension());
    assertEquals(false, accepted.blocking());

    // The reader gives the snapshot the manifest's `info.snapshot` names, which `ae render` reads.
    var manifest =
        (JsonObject) canonical(Files.readAllBytes(planDirectory(planId).resolve("manifest.json")));
    var info = (JsonObject) manifest.members().get("info");

    assertEquals(
        ((JsonString) info.members().get("snapshot")).value(), accepted.origin().snapshot());
    // One cell to a unit, from x 0 to x 1, expecting the snapshot's air and writing stone.
    assertEquals(
        List.of(
            List.of(new Cell(new Position(0, 0, 0), PlanData.AIR, PlanData.STONE)),
            List.of(new Cell(new Position(1, 0, 0), PlanData.AIR, PlanData.STONE))),
        accepted.cells().units());
  }

  @Test
  void givesTheSupportsOfThePlansBlocksThatNoWriteCellIsAtInAscendingOrder() throws IOException {
    // Short grass over the floor and past its end, and over the next row, where there is no floor.
    write(
        "tuft.ae",
        """
        cells tuft {
          box = {
            min = [0, 1, 0]
            max = [2, 1, 1]
          }
          block = "minecraft:grass"
        }
        """);

    var accepted =
        assertInstanceOf(PlanReading.Accepted.class, read(plan(FLOOR, PlanData.supported())));

    // The cell under each grass block, except the floor's own two, which are write
    // cells, ascending by y, then z, then x.
    assertEquals(
        List.of(
            new Position(2, 0, 0),
            new Position(0, 0, 1),
            new Position(1, 0, 1),
            new Position(2, 0, 1)),
        accepted.supports().whole());
    // A plan of blocks with no support has none.
    assertEquals(
        List.of(), assertInstanceOf(PlanReading.Accepted.class, read(planId)).supports().whole());
  }

  @Test
  void givesSupportsFromARegistryOnlyTheSchemaAccepts() throws IOException {
    // A plan is refused for a registry that breaks its schema and no more, so a support rule that
    // names a property stone lacks is read, as no state holds it, and the rule after it counts.
    String registry = new String(PlanData.registry().toBytes(), StandardCharsets.UTF_8);
    String stone =
        "\"minecraft:stone\":{\"mod\":\"minecraft\",\"states\":"
            + "{\"default\":{},\"properties\":{}},\"traits\":";
    assertTrue(registry.contains(stone + "{\"block_entity\":false}"));
    String ruled =
        registry.replace(
            stone + "{\"block_entity\":false}",
            stone
                + "{\"block_entity\":false,\"support\":["
                + "{\"direction\":\"east\",\"when\":{\"nope\":\"x\"}},"
                + "{\"direction\":\"down\",\"when\":{}},"
                + "{\"direction\":\"east\",\"when\":{}}]}");

    var accepted =
        assertInstanceOf(PlanReading.Accepted.class, read(reseal("registry.json", ruled)));

    assertEquals(
        List.of(new Position(0, -1, 0), new Position(1, -1, 0)), accepted.supports().whole());
  }

  @Test
  void acceptsABlockingPlanAndSaysThatItBlocks() throws IOException {
    String blocking = plan(FLOOR.replace("minecraft:stone", "minecraft:chest"));

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(blocking));

    assertTrue(accepted.blocking());
  }

  @Test
  void ignoresWhatTheRendersAndIrDirectoriesHold() throws IOException {
    write(".ae/plans/" + planId + "/ir/stage.txt", "not json");
    write(".ae/plans/" + planId + "/renders/top.png", "not json");

    assertInstanceOf(PlanReading.Accepted.class, read(planId));
  }

  @Test
  void refusesAPlanWithNoDirectoryAsUnknown() throws IOException {
    assertEquals(PlanReading.Stage.UNKNOWN, refusal("p-0000000000000000").stage());
  }

  @Test
  void refusesAFileThatIsNoFileOfAPlan() throws IOException {
    write(".ae/plans/" + planId + "/notes.txt", "hello");

    assertEquals(PlanReading.Stage.FILES, refusal(planId).stage());
  }

  @Test
  void acceptsAReportFileThatIsNamedAsTheContractSaysAndListedInTheManifest() throws IOException {
    String id = reseal("reports/tools.look_2.json", "{\"a\":{\"b\":[1]}}");

    assertInstanceOf(PlanReading.Accepted.class, read(id));
  }

  @Test
  void refusesAReportFileWhoseNameIsNotTwoNamesAndJsonAtTheReportsStage() throws IOException {
    // One name, a capital, three names, another extension, a deeper path
    // and names that do not start with a letter.
    for (String name :
        List.of(
            "shelf.json",
            "Tools.look.json",
            "a.b.c.json",
            "a.b.txt",
            "a/b.json",
            "1a.b.json",
            "a.1b.json",
            "a..json")) {
      Path file = planDirectory(planId).resolve("reports").resolve(name);
      Files.createDirectories(file.getParent());
      Files.writeString(file, "{}", StandardCharsets.UTF_8);

      assertEquals(PlanReading.Stage.REPORTS, refusal(planId).stage(), name);

      Files.delete(file);
    }
  }

  @Test
  void refusesAReportFileThatIsNotACanonicalObjectAtTheReportsStage() throws IOException {
    // It is refused at the reports stage whichever rule of canonical JSON or of an object it
    // breaks, and not as a file that is not canonical JSON.
    for (String bytes : List.of("{ }", "{}\n", "[]", "1", "\"x\"", "null", "", "{\"a\":1.0}")) {
      String id = reseal("reports/tools.look.json", bytes);

      assertEquals(PlanReading.Stage.REPORTS, refusal(id).stage(), bytes);
    }
  }

  @Test
  void refusesAFileOutsideReportsBeforeAReportFile() throws IOException {
    // The reports stage comes after the stage of the other files. The files are read
    // in code point order, so the stray file must come after `reports/` to be read after the
    // report file: a file that sorts first is refused before the report file is read.
    write(".ae/plans/" + planId + "/reports/shelf.json", "{}");
    write(".ae/plans/" + planId + "/stray.txt", "hello");

    assertEquals(PlanReading.Stage.FILES, refusal(planId).stage());
  }

  @Test
  void defersTheFirstReportFailureUntilAfterRequiredFiles() throws IOException {
    write(".ae/plans/" + planId + "/reports/a.bad.json", "[]");
    write(".ae/plans/" + planId + "/reports/z.json", "{}");

    var report = assertInstanceOf(org.assemblyengine.engine.reader.Refusal.class, read(planId));
    assertEquals(PlanReading.Stage.REPORTS.cause(), report.cause());
    assertEquals("reports/a.bad.json is not a canonical JSON object", report.reason());
    assertTrue(report.file().isEmpty());

    for (String required : List.of("manifest.json", "registry.json", "order.json")) {
      Path file = planDirectory(planId).resolve(required);
      byte[] original = Files.readAllBytes(file);
      Files.delete(file);
      assertEquals(
          new TestRefusal(PlanReading.Stage.FILES, required + " is missing"), refusal(planId));
      Files.write(file, original);
    }
  }

  @Test
  void reportFailureYieldsToFileFailuresAndPrecedesLaterChecks() throws IOException {
    write(".ae/plans/" + planId + "/reports/a.bad.json", "[]");
    write(".ae/plans/" + planId + "/views.json", "{ }");
    assertEquals(
        new TestRefusal(PlanReading.Stage.FILES, "views.json is not canonical JSON"),
        refusal(planId));

    write(".ae/plans/" + planId + "/views.json", "[]");
    assertEquals(
        new TestRefusal(
            PlanReading.Stage.REPORTS, "reports/a.bad.json is not a canonical JSON object"),
        refusal(planId));

    Files.delete(planDirectory(planId).resolve("views.json"));
    Path wrongId = planDirectory("p-0000000000000000");
    Files.move(planDirectory(planId), wrongId);
    assertEquals(
        new TestRefusal(
            PlanReading.Stage.REPORTS, "reports/a.bad.json is not a canonical JSON object"),
        refusal("p-0000000000000000"));
    Files.delete(wrongId.resolve("reports/a.bad.json"));
    assertEquals(PlanReading.Stage.IDENTITY, refusal("p-0000000000000000").stage());
  }

  @Test
  void reportFailurePrecedesAnInvalidRegistrySchema() throws IOException {
    String id = reseal("registry.json", "[]");
    assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage());

    write(".ae/plans/" + id + "/reports/a.bad.json", "[]");
    assertEquals(
        new TestRefusal(
            PlanReading.Stage.REPORTS, "reports/a.bad.json is not a canonical JSON object"),
        refusal(id));
  }

  @Test
  void refusesAReportFileTheManifestDoesNotListOrFingerprintsOtherwise() throws IOException {
    // A well-formed report file is a file of the plan like any other.
    write(".ae/plans/" + planId + "/reports/tools.look.json", "{}");

    assertEquals(PlanReading.Stage.FINGERPRINTS, refusal(planId).stage());

    String id = reseal("reports/tools.look.json", "{}");
    Files.writeString(
        planDirectory(id).resolve("reports/tools.look.json"), "{\"a\":1}", StandardCharsets.UTF_8);

    assertEquals(PlanReading.Stage.FINGERPRINTS, refusal(id).stage());
  }

  @Test
  void refusesACellFileWhoseNameIsNotAChunk() throws IOException {
    Files.copy(
        planDirectory(planId).resolve("cells/c.0.0.json"),
        planDirectory(planId).resolve("cells/c.00.0.json"));

    assertEquals(PlanReading.Stage.FILES, refusal(planId).stage());
  }

  @Test
  void refusesAFileOfAPlanWrittenWithGzipFiles() throws IOException {
    Path order = planDirectory(planId).resolve("order.json");
    Files.move(order, planDirectory(planId).resolve("order.json.gz"));

    assertEquals(
        new TestRefusal(PlanReading.Stage.FILES, "order.json.gz is not a file of a plan"),
        refusal(planId));
  }

  @Test
  void refusesAFileThatIsNotCanonicalJson() throws IOException {
    Files.writeString(
        planDirectory(planId).resolve("registry.json"), "{ }", StandardCharsets.UTF_8);

    assertEquals(PlanReading.Stage.FILES, refusal(planId).stage());
  }

  @Test
  void refusesAFileWhoseBytesAreNotThoseTheManifestFingerprints() throws IOException {
    Files.write(
        planDirectory(planId).resolve("cells/c.0.0.json"), "[]".getBytes(StandardCharsets.UTF_8));

    assertEquals(PlanReading.Stage.FINGERPRINTS, refusal(planId).stage());
  }

  @Test
  void refusesADirectoryThatTheManifestsPlanIdDoesNotName() throws IOException {
    Files.move(planDirectory(planId), planDirectory("p-0123456789abcdef"));

    assertEquals(PlanReading.Stage.IDENTITY, refusal("p-0123456789abcdef").stage());
  }

  @Test
  void refusesAManifestWhosePlanIdIsNotComputedFromIt() throws IOException {
    Path manifest = planDirectory(planId).resolve("manifest.json");
    String text = Files.readString(manifest, StandardCharsets.UTF_8);
    Files.writeString(manifest, text.replace("\"blocking\":false", "\"blocking\":true"));

    assertEquals(PlanReading.Stage.IDENTITY, refusal(planId).stage());
  }

  @Test
  void refusesACellFileThatBreaksItsSchema() throws IOException {
    // The members stay in code point order, so the file is canonical and only the schema refuses
    // it.
    String extra = cell("[0,0,0]").replace("\"from\"", "\"extra\":1,\"from\"");
    String id = reseal("cells/c.0.0.json", "[" + extra + "]");

    assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage());
  }

  @Test
  void refusesAnOrderThatBreaksItsSchema() throws IOException {
    String id = reseal("order.json", "{\"units\":[[]]}");

    assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage());
  }

  @Test
  void refusesACellOutsideTheChunkItsFileNames() throws IOException {
    String id = reseal("cells/c.0.0.json", "[" + cell("[16,0,0]") + "]");

    assertEquals(PlanReading.Stage.CELLS, refusal(id).stage());
  }

  @Test
  void refusesCellsThatAreNotInAscendingOrder() throws IOException {
    String backwards = cell("[1,0,0]") + "," + cell("[0,0,0]");
    String id = reseal("cells/c.0.0.json", "[" + backwards + "]");

    assertEquals(PlanReading.Stage.CELLS, refusal(id).stage());
  }

  @Test
  void refusesUnitsThatMissACellRepeatOneOrNameAPositionThatIsNoCell() throws IOException {
    for (String units :
        List.of(
            "[[[0,0,0]]]", "[[[0,0,0]],[[0,0,0]],[[1,0,0]]]", "[[[0,0,0]],[[1,0,0]],[[2,0,0]]]")) {
      String id = reseal("order.json", "{\"units\":" + units + "}");

      assertEquals(PlanReading.Stage.CELLS, refusal(id).stage(), units);
    }
  }

  @Test
  void givesNoStagesForAPlanWithoutStagesJson() throws IOException {
    // A plan made without `--stage` has no `stages.json`.
    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(planId));

    assertTrue(accepted.staging().isEmpty());
    assertEquals(List.of(), accepted.supports().stages());
  }

  @Test
  void acceptsStagesThatAddUpToTheUnitsWithinMaxCellsAndGivesThem() throws IOException {
    // The floor's two cells are a unit each.
    for (var stages :
        Map.of(
                "{\"max_cells\":1,\"stages\":[1,1]}", new Staging(1, List.of(1, 1)),
                "{\"max_cells\":2,\"stages\":[2]}", new Staging(2, List.of(2)),
                // How the units were split is not the reader's to check: `ae plan`
                // fixes it, and a plan whose bytes are as written cannot break it.
                "{\"max_cells\":2000000,\"stages\":[1,1]}", new Staging(2_000_000, List.of(1, 1)))
            .entrySet()) {
      String id = reseal("stages.json", stages.getKey());

      var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id), stages.getKey());

      assertEquals(stages.getValue(), accepted.staging().orElseThrow(), stages.getKey());
      assertEquals(
          stages.getValue().stages().stream().map(count -> List.of()).toList(),
          accepted.supports().stages(),
          stages.getKey());
    }
  }

  @Test
  void refusesStagesThatBreakTheSchema() throws IOException {
    // Both members, `max_cells` from 1 to 2,000,000, counts of at least 1, no other
    // member.
    for (String stages :
        List.of(
            "{\"max_cells\":0,\"stages\":[2]}",
            "{\"max_cells\":2000001,\"stages\":[2]}",
            "{\"max_cells\":\"2\",\"stages\":[2]}",
            "{\"stages\":[2]}",
            "{\"max_cells\":2}",
            "{\"max_cells\":2,\"stages\":[0,2]}",
            "{\"max_cells\":2,\"stages\":[-1,3]}",
            "{\"max_cells\":2,\"stages\":[[2]]}",
            "{\"max_cells\":2,\"stages\":2}",
            "{\"extra\":1,\"max_cells\":2,\"stages\":[2]}",
            "[2]")) {
      String id = reseal("stages.json", stages);

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), stages);
    }
  }

  @Test
  void refusesStagesThatDoNotAddUpToTheUnits() throws IOException {
    // Two units, so the counts add up to 2.
    for (String stages :
        List.of(
            "{\"max_cells\":9,\"stages\":[1]}",
            "{\"max_cells\":9,\"stages\":[1,1,1]}",
            "{\"max_cells\":9,\"stages\":[3]}",
            "{\"max_cells\":9,\"stages\":[9223372036854775807]}",
            "{\"max_cells\":9,\"stages\":[]}")) {
      String id = reseal("stages.json", stages);

      assertEquals(PlanReading.Stage.CELLS, refusal(id).stage(), stages);
    }
  }

  @Test
  void refusesAStageOfMoreCellsThanMaxCells() throws IOException {
    // The two units are a cell each.
    String id = reseal("stages.json", "{\"max_cells\":1,\"stages\":[2]}");

    assertEquals(PlanReading.Stage.CELLS, refusal(id).stage());
  }

  @Test
  void acceptsDowngradesThatMatchTheSchemaInOrderOfElementAndThenCode() throws IOException {
    // The reader holds the file to its schema and order, not to the findings, which a
    // plan does not record.
    for (String downgrades :
        List.of(
            "{\"downgrades\":[" + downgrade("floor", "AE4171", "Shored up by hand.") + "]}",
            "{\"downgrades\":["
                + downgrade("floor", "AE4170", " ")
                + ","
                + downgrade("floor", "AE4171", "r")
                + ","
                + downgrade("floor_b", "AE4170", "r")
                + "]}")) {
      String id = reseal("downgrades.json", downgrades);

      assertInstanceOf(PlanReading.Accepted.class, read(id), downgrades);
    }
  }

  @Test
  void acceptsTheDowngradesThatThePlanWritesForTwoFindingsOfOneElement() throws IOException {
    // The writer's order is the reader's: blocks written `AE4171` first still give
    // `AE4170` first, which the reader requires.
    var written =
        Downgrades.of(DowngradesTest.bothDowngraded(), DowngradesTest.RAISED).file().orElseThrow();
    String id =
        reseal("downgrades.json", new String(CanonicalJson.write(written), StandardCharsets.UTF_8));

    assertInstanceOf(PlanReading.Accepted.class, read(id));
  }

  @Test
  void refusesDowngradesThatBreakTheSchemaOrItsOrderAtTheSchemaStage() throws IOException {
    String entry = downgrade("floor", "AE4171", "r");
    for (String downgrades :
        List.of(
            "{\"downgrades\":[]}",
            "{}",
            "[" + entry + "]",
            "{\"downgrades\":[" + entry + "],\"extra\":1}",
            "{\"downgrades\":[" + downgrade("floor", "AE4171", "") + "]}",
            "{\"downgrades\":[" + downgrade("floor", "AE9171", "r") + "]}",
            "{\"downgrades\":[" + downgrade("floor", "ae4171", "r") + "]}",
            "{\"downgrades\":[" + downgrade("Floor", "AE4171", "r") + "]}",
            "{\"downgrades\":[{\"code\":\"AE4171\",\"element\":\"floor\",\"reason\":\"r\"}]}",
            "{\"downgrades\":[{\"cause\":\"open_seam\",\"code\":\"AE4171\",\"element\":\"floor\","
                + "\"extra\":1,\"reason\":\"r\"}]}",
            "{\"downgrades\":[{\"cause\":\"open_seam\",\"code\":4171,\"element\":\"floor\","
                + "\"reason\":\"r\"}]}",
            // Two entries of one element and code, and two out of order by code and by element.
            "{\"downgrades\":[" + entry + "," + entry + "]}",
            // An element can have several findings of `AE4173`, which share one entry.
            "{\"downgrades\":["
                + downgrade("floor", "AE4173", "r")
                + ","
                + downgrade("floor", "AE4173", "r")
                + "]}",
            "{\"downgrades\":[" + entry + "," + downgrade("floor", "AE4170", "r") + "]}",
            "{\"downgrades\":[" + downgrade("floor_b", "AE4170", "r") + "," + entry + "]}")) {
      String id = reseal("downgrades.json", downgrades);

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), downgrades);
    }
  }

  @Test
  void givesTheCellsOfTheFloatingComponentsAndNoneWithoutFloatingJson() throws IOException {
    var none = assertInstanceOf(PlanReading.Accepted.class, read(planId));
    // The first component reaches past the lowest cell of the second.
    String id = reseal("floating.json", "{\"components\":[[[1,0,0],[1,3,0]],[[0,2,0]]]}");
    var floating = assertInstanceOf(PlanReading.Accepted.class, read(id));

    assertEquals(Set.of(), none.floating());
    assertEquals(
        Set.of(new Position(1, 0, 0), new Position(1, 3, 0), new Position(0, 2, 0)),
        floating.floating());
  }

  @Test
  void refusesFloatingThatBreaksItsSchemaAtTheSchemaStage() throws IOException {
    for (String floating :
        List.of(
            "{}",
            "{\"components\":[]}",
            "{\"components\":[[]]}",
            "{\"components\":[[[0,0]]]}",
            "{\"components\":[[[0,0,0]]],\"extra\":1}")) {
      String id = reseal("floating.json", floating);

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), floating);
    }
  }

  @Test
  void refusesFloatingCellsOutOfOrderOrNamedTwiceAtTheCellsStage() throws IOException {
    for (String floating :
        List.of(
            // Within a component, between the lowest cells of two, and one cell twice.
            "{\"components\":[[[0,1,0],[0,0,0]]]}",
            "{\"components\":[[[0,0,0],[0,0,0]]]}",
            "{\"components\":[[[0,1,0]],[[0,0,0]]]}",
            "{\"components\":[[[0,0,0],[0,1,0]],[[0,1,0]]]}")) {
      String id = reseal("floating.json", floating);

      assertEquals(PlanReading.Stage.CELLS, refusal(id).stage(), floating);
    }
  }

  // An entry of `downgrades.json` for a finding of the cause `open_seam`, as canonical JSON.
  private static String downgrade(String element, String code, String reason) {
    return "{\"cause\":\"open_seam\",\"code\":\""
        + code
        + "\",\"element\":\""
        + element
        + "\",\"reason\":\""
        + reason
        + "\"}";
  }

  @Test
  void acceptsViewsThatMatchTheSchemaInOrderOfNameAndGivesThem() throws IOException {
    // The entries are in order of name, each with its `look` and `box`.
    String id =
        reseal(
            "views.json",
            "{\"views\":["
                + view("aerial", "\"top\"", BOX)
                + ","
                + view("hall", "\"iso\"", BOX)
                + ","
                + view("hall_b", "\"top\"", BOX)
                + "]}");

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    assertEquals(
        List.of("aerial", "hall", "hall_b"),
        accepted.views().stream().map(PlanReading.View::name).toList());
    assertEquals("iso", accepted.view("hall").orElseThrow().look());
    assertEquals(new Position(7, 3, 7), accepted.view("hall").orElseThrow().max());
  }

  @Test
  void refusesViewsThatBreakTheSchemaOrItsOrderAtTheSchemaStage() throws IOException {
    // A look the reader let through would end in a fault where a view is framed, so
    // each look and each name `ae render` builds in is refused here.
    String aerial = view("aerial", "\"top\"", BOX);
    for (String views :
        List.of(
            "{\"views\":[]}",
            "{}",
            "[" + aerial + "]",
            "{\"extra\":1,\"views\":[" + aerial + "]}",
            // Two entries out of order by name, and two of one name.
            "{\"views\":[" + view("hall", "\"top\"", BOX) + "," + aerial + "]}",
            "{\"views\":[" + aerial + "," + aerial + "]}",
            "{\"views\":[" + view("Aerial", "\"top\"", BOX) + "]}",
            // The names of the views `ae render` builds in.
            "{\"views\":[" + view("top", "\"top\"", BOX) + "]}",
            "{\"views\":[" + view("iso", "\"iso\"", BOX) + "]}",
            // A look that is no look, which compares by code point, and one that is no string.
            "{\"views\":[" + view("aerial", "\"side\"", BOX) + "]}",
            "{\"views\":[" + view("aerial", "\"TOP\"", BOX) + "]}",
            "{\"views\":[" + view("aerial", "1", BOX) + "]}",
            // A box missing a corner, and one with a corner that is no cell.
            "{\"views\":[" + view("aerial", "\"top\"", "{\"max\":[7,3,7]}") + "]}",
            "{\"views\":[" + view("aerial", "\"top\"", "{\"min\":[0,0,0]}") + "]}",
            "{\"views\":[" + view("aerial", "\"top\"", "{\"max\":[7,3],\"min\":[0,0,0]}") + "]}",
            "{\"views\":[{\"look\":\"top\",\"name\":\"aerial\"}]}",
            "{\"views\":[{\"box\":" + BOX + ",\"name\":\"aerial\"}]}")) {
      String id = reseal("views.json", views);

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), views);
    }
  }

  // An entry of `views.json` as canonical JSON, with the look and the box given as canonical JSON.
  private static String view(String name, String look, String box) {
    return "{\"box\":" + box + ",\"look\":" + look + ",\"name\":\"" + name + "\"}";
  }

  @Test
  void acceptsACellWithNoOwnerAndAnElementThatOwnsNoCell() throws IOException {
    // A null owner is admitted, and the manifest lists an element whether or not it owns a
    // cell. The floor's second cell still names `core:base`, so the role stays listed.
    String id =
        reseal("cells/c.0.0.json", cells(NO_OWNER), Map.of("elements", "[\"floor\",\"wall\"]"));

    assertInstanceOf(PlanReading.Accepted.class, read(id));
  }

  @Test
  void acceptsAManifestWithARuleMarginFromOneToSixteen() throws IOException {
    // The margin an extension rule declares is in the plan's identity.
    for (String margin : List.of("1", "7", "16")) {
      String id = resealManifest(Map.of("rule_margin", margin));

      assertInstanceOf(PlanReading.Accepted.class, read(id), margin);
    }
  }

  @Test
  void refusesAManifestWhoseRuleMarginIsNotAnIntegerFromOneToSixteen() throws IOException {
    // The manifest schema bounds it.
    for (String margin : List.of("0", "17", "-1", "\"16\"", "null")) {
      String id = resealManifest(Map.of("rule_margin", margin));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), margin);
    }
  }

  @Test
  void acceptsAManifestWithReleasesAndGivesThemInOrder() throws IOException {
    // The names are in the plan's identity and the reader keeps them.
    String id = resealManifest(Map.of("releases", "[\"gate\",\"wall\"]", "released_through", "4"));

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    assertEquals(List.of("gate", "wall"), accepted.releases().names());
    assertEquals(4, accepted.releases().through());

    var plain = assertInstanceOf(PlanReading.Accepted.class, read(planId));

    assertEquals(List.of(), plain.releases().names());
    assertEquals(0, plain.releases().through());
  }

  @Test
  void refusesReleasedThroughThatIsMissingAloneOrOutOfRange() throws IOException {
    // The member is in the manifest exactly when `releases` is, and is a receipt
    // number.
    for (String through : List.of("0", "-1", "1000000000000", "\"4\"", "null")) {
      String id = resealManifest(Map.of("releases", "[\"gate\"]", "released_through", through));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), through);
    }

    assertEquals(
        PlanReading.Stage.SCHEMA,
        refusal(resealManifest(Map.of("releases", "[\"gate\"]"))).stage());
    assertEquals(
        PlanReading.Stage.SCHEMA, refusal(resealManifest(Map.of("released_through", "4"))).stage());
  }

  @Test
  void refusesReleasesThatAreEmptyOutOfOrderRepeatedNamedBadlyOrAnElementOfTheSite()
      throws IOException {
    // The member is absent rather than empty, in strictly ascending
    // order, and holds names of no element of the site.
    for (String releases :
        List.of(
            "[]",
            "[\"wall\",\"gate\"]",
            "[\"gate\",\"gate\"]",
            "[\"Gate\"]",
            "[\"floor\"]",
            "[\"gate\",\"floor\"]",
            "\"gate\"")) {
      String id = resealManifest(Map.of("releases", releases, "released_through", "4"));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), releases);
    }
  }

  @Test
  void acceptsAManifestWithDataFilesAndGivesThemInOrder() throws IOException {
    // The paths are in the plan's identity and the reader keeps them.
    String id =
        resealManifest(
            Map.of(
                "data_files", "[\"data/boards/slate.txt\",\"data/tablet.txt\",\"data/v_2.x1\"]"));

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    assertEquals(
        List.of("data/boards/slate.txt", "data/tablet.txt", "data/v_2.x1"), accepted.dataFiles());

    assertEquals(List.of(), assertInstanceOf(PlanReading.Accepted.class, read(planId)).dataFiles());
  }

  @Test
  void refusesDataFilesThatAreEmptyOutOfOrderRepeatedOrNotThePathOfADataFile() throws IOException {
    // At least one path, each `data/` and a path of a data file, in strictly
    // ascending order.
    for (String dataFiles :
        List.of(
            "[]",
            "[\"data/b.txt\",\"data/a.txt\"]",
            "[\"data/a.txt\",\"data/a.txt\"]",
            "[\"a.txt\"]",
            "[\"data/\"]",
            "[\"data/../a.txt\"]",
            "[\"data/A.txt\"]",
            "[\"data/a//b.txt\"]",
            "[\"data/a.b.c\"]",
            "[\"/data/a.txt\"]",
            "[\"data/.a\"]",
            "\"data/a.txt\"")) {
      String id = resealManifest(Map.of("data_files", dataFiles));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), dataFiles);
    }
  }

  @Test
  void refusesAManifestWhoseElementsAreOutOfOrderOrRepeated() throws IOException {
    // The order is checked with the schemas.
    for (String elements : List.of("[\"wall\",\"floor\"]", "[\"floor\",\"floor\"]")) {
      String id = resealManifest(Map.of("elements", elements));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), elements);
    }
  }

  @Test
  void refusesAnOwnerOrARoleThatBreaksTheSchema() throws IOException {
    for (String owner :
        List.of(
            "{\"element\":\"floor\"}",
            "{\"element\":\"Floor\",\"role\":\"core:base\"}",
            "{\"element\":\"floor\",\"role\":\"base\"}",
            "\"floor\"")) {
      String id = reseal("cells/c.0.0.json", cells(owner));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), owner);
    }

    for (String roles :
        List.of(
            "{\"core:base\":{\"class\":\"wall\",\"scoped\":false}}",
            "{\"core:base\":{\"class\":\"body\"}}",
            "{\"base\":" + BASE + "}")) {
      String id = resealManifest(Map.of("roles", roles));

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), roles);
    }
  }

  @Test
  void refusesAnOwnerWhoseElementTheManifestDoesNotList() throws IOException {
    String owner = "{\"element\":\"wall\",\"role\":\"core:base\"}";
    String id = reseal("cells/c.0.0.json", cells(owner));

    assertEquals(PlanReading.Stage.CELLS, refusal(id).stage());
  }

  @Test
  void refusesAnOwnerWhoseRoleTheManifestDoesNotList() throws IOException {
    // The role is well formed, and listed nowhere.
    String owner = "{\"element\":\"floor\",\"role\":\"test:trim\"}";
    String id = reseal("cells/c.0.0.json", cells(owner));

    assertEquals(PlanReading.Stage.CELLS, refusal(id).stage());
  }

  @Test
  void refusesARoleThatNoOwnerNames() throws IOException {
    // Once with a role beside `core:base`, and once with `core:base` when no cell has
    // an owner.
    String extra =
        resealManifest(Map.of("roles", "{\"core:base\":" + BASE + ",\"test:trim\":" + BASE + "}"));

    assertEquals(PlanReading.Stage.CELLS, refusal(extra).stage());

    String unowned = "[" + cell("[0,0,0]", NO_OWNER) + "," + cell("[1,0,0]", NO_OWNER) + "]";
    String id = reseal("cells/c.0.0.json", unowned);

    assertEquals(PlanReading.Stage.CELLS, refusal(id).stage());

    String none = reseal("cells/c.0.0.json", unowned, Map.of("roles", "{}"));

    assertInstanceOf(PlanReading.Accepted.class, read(none));
  }

  @Test
  void acceptsUnitsThatGroupCellsAndAnyOrderOfThem() throws IOException {
    String id = reseal("order.json", "{\"units\":[[[1,0,0],[0,0,0]]]}");

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    assertEquals(1, accepted.cells().units().size());
    assertEquals(new Position(1, 0, 0), accepted.cells().units().getFirst().getFirst().at());
  }

  // A confirm cell of dirt at a position, with the owner given as canonical JSON.
  private static String confirm(String at, String owner) {
    return "{\"at\":"
        + at
        + ",\"from\":{\"block\":\"minecraft:dirt\",\"properties\":{}},\"kind\":\"confirm\","
        + "\"owner\":"
        + owner
        + "}";
  }

  // Replaces the floor's first cell with a confirm cell and the units with the second cell alone,
  // the plan a floor that adopts dirt in place at x 0 would make, and returns its id.
  private String adoptFirst(String confirm) throws IOException {
    planId = reseal("cells/c.0.0.json", "[" + confirm + "," + cell("[1,0,0]") + "]");

    return reseal("order.json", "{\"units\":[[[1,0,0]]]}");
  }

  private static final String FLOOR_OWNER = "{\"element\":\"floor\",\"role\":\"core:base\"}";

  @Test
  void acceptsAConfirmCellAndGivesItApartFromTheUnitsWithItsBlockAmongThePlans()
      throws IOException {
    String id = adoptFirst(confirm("[0,0,0]", FLOOR_OWNER));

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    // No unit holds the confirm cell, and its `from` is a block of the plan, whose
    // family the plan's registry gives.
    assertEquals(
        List.of(List.of(new Cell(new Position(1, 0, 0), PlanData.AIR, PlanData.STONE))),
        accepted.cells().units());
    assertEquals(
        List.of(new PlanReading.Confirm(new Position(0, 0, 0), PlanData.DIRT, "floor")),
        accepted.cells().confirms());
    assertEquals(
        List.of("minecraft:air", "minecraft:dirt", "minecraft:stone"),
        List.copyOf(accepted.blocks()));
    assertTrue(accepted.families().containsKey("minecraft:dirt"));
  }

  @Test
  void refusesAConfirmCellWithAToOrNoOwnerAWriteCellWithNoToAndAnyOtherKind() throws IOException {
    String adopted = confirm("[0,0,0]", FLOOR_OWNER);
    // `to` sorts last, so it goes before the cell's closing brace.
    String confirmWithTo = adopted.substring(0, adopted.length() - 1) + ",\"to\":" + STONE + "}";
    String writeWithoutTo = cell("[0,0,0]").replace(",\"to\":" + STONE, "");
    String otherKind = cell("[0,0,0]").replace("\"write\"", "\"erase\"");

    for (String first :
        List.of(confirmWithTo, confirm("[0,0,0]", NO_OWNER), writeWithoutTo, otherKind)) {
      String id = reseal("cells/c.0.0.json", "[" + first + "," + cell("[1,0,0]") + "]");

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), first);
    }
  }

  // A clear cell of stone at a position, with the owner given as canonical JSON.
  private static String clear(String at, String owner) {
    return "{\"at\":" + at + ",\"from\":" + STONE + ",\"kind\":\"clear\",\"owner\":" + owner + "}";
  }

  @Test
  void acceptsAClearCellAndGivesItAsATransactionCellThatWritesAir() throws IOException {
    // A clear cell has no `to`, and writes air, owned or not.
    for (String owner : List.of(FLOOR_OWNER, NO_OWNER)) {
      String id =
          reseal("cells/c.0.0.json", "[" + clear("[0,0,0]", owner) + "," + cell("[1,0,0]") + "]");

      var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id), owner);

      assertEquals(
          List.of(
              List.of(new Cell(new Position(0, 0, 0), PlanData.STONE, PlanData.AIR)),
              List.of(new Cell(new Position(1, 0, 0), PlanData.AIR, PlanData.STONE))),
          accepted.cells().units(),
          owner);
      // The owner of a clear cell is the owner of a write cell: what a merge records.
      assertEquals(
          owner.equals(NO_OWNER) ? null : new PlanCell.Owner("floor", PlanCell.Role.BASE),
          accepted.cells().owners().get(new Position(0, 0, 0)),
          owner);
    }
  }

  @Test
  void refusesAWriteCellToAirAndAClearCellWithAToOrCoOwners() throws IOException {
    // A cell planned to air is a clear cell, which has no `to`, and air is never
    // co-owned. Members are in code point order, so that only the schema refuses each.
    String writeToAir = cell("[0,0,0]").replace(",\"to\":" + STONE, ",\"to\":" + AIR);
    String owned = clear("[0,0,0]", FLOOR_OWNER);
    String clearWithTo = owned.substring(0, owned.length() - 1) + ",\"to\":" + AIR + "}";
    String coOwnedClear = owned.replace(",\"from\"", ",\"co_owners\":[\"wall\"],\"from\"");

    for (String first : List.of(writeToAir, clearWithTo, coOwnedClear)) {
      String id = reseal("cells/c.0.0.json", "[" + first + "," + cell("[1,0,0]") + "]");

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), first);
    }
  }

  @Test
  void refusesUnitsThatHoldAConfirmCellAndAConfirmCellOfNoListedElement() throws IOException {
    // The units of the plan the floor made still hold x 0, now a confirm cell.
    String held =
        reseal(
            "cells/c.0.0.json",
            "[" + confirm("[0,0,0]", FLOOR_OWNER) + "," + cell("[1,0,0]") + "]");

    assertEquals(PlanReading.Stage.CELLS, refusal(held).stage());

    // A confirm cell's owner must be an element the manifest lists too.
    String wall = adoptFirst(confirm("[0,0,0]", "{\"element\":\"wall\",\"role\":\"core:base\"}"));

    assertEquals(PlanReading.Stage.CELLS, refusal(wall).stage());
  }

  // A conflict cell at a position, with the names given as canonical JSON.
  private static String conflict(String at, String elements) {
    return "{\"at\":" + at + ",\"elements\":" + elements + ",\"kind\":\"conflict\"}";
  }

  // The floor's second cell, with the `co_owners` given as canonical JSON.
  private static String coOwned(String coOwners) {
    return cell("[1,0,0]").replace(",\"from\"", ",\"co_owners\":" + coOwners + ",\"from\"");
  }

  // Replaces the floor's cells with the first and second given, the units with the second alone,
  // and the manifest's elements with those given, and returns the plan's id.
  private String conflictFirst(String first, String second, String elements) throws IOException {
    planId =
        reseal("cells/c.0.0.json", "[" + first + "," + second + "]", Map.of("elements", elements));

    return reseal("order.json", "{\"units\":[[[1,0,0]]]}");
  }

  @Test
  void acceptsAConflictCellApartFromTheUnitsAndTheCoOwnersOfAWriteCell() throws IOException {
    String id =
        conflictFirst(
            conflict("[0,0,0]", "[\"floor\",\"wall\"]"),
            coOwned("[\"wall\"]"),
            "[\"floor\",\"wall\"]");

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    // No unit holds the conflict cell, which has no owner, and the write cell's owner has the
    // co-owner its `co_owners` names.
    assertEquals(
        List.of(List.of(new Cell(new Position(1, 0, 0), PlanData.AIR, PlanData.STONE))),
        accepted.cells().units());
    assertEquals(List.of(new Position(0, 0, 0)), accepted.cells().conflicts());
    assertEquals(List.of(), accepted.cells().confirms());
    assertEquals(
        Map.of(new Position(1, 0, 0), new PlanCell.Owner("floor", PlanCell.Role.BASE)),
        accepted.cells().owners());
    assertEquals(Map.of(new Position(1, 0, 0), List.of("wall")), accepted.cells().coOwners());
  }

  @Test
  void refusesACoOwnerOrAConflictsContenderOfNoListedElement() throws IOException {
    // The manifest lists the floor alone.
    String coOwner =
        conflictFirst(
            conflict("[0,0,0]", "[\"floor\",\"gate\"]"),
            coOwned("[\"wall\"]"),
            "[\"floor\",\"gate\"]");

    assertEquals(PlanReading.Stage.CELLS, refusal(coOwner).stage());

    String contender =
        conflictFirst(
            conflict("[0,0,0]", "[\"floor\",\"wall\"]"),
            coOwned("[\"gate\"]"),
            "[\"floor\",\"gate\"]");

    assertEquals(PlanReading.Stage.CELLS, refusal(contender).stage());
  }

  @Test
  void refusesAConflictCellOrCoOwnersThatBreakTheSchema() throws IOException {
    // One contender, a repeated one, a `from` and an `owner`, each in code point order of the
    // members so that only the schema refuses it.
    String twoNames = conflict("[0,0,0]", "[\"floor\",\"wall\"]");

    for (String first :
        List.of(
            conflict("[0,0,0]", "[\"floor\"]"),
            conflict("[0,0,0]", "[\"floor\",\"floor\"]"),
            twoNames.replace(",\"kind\"", ",\"from\":" + AIR + ",\"kind\""),
            twoNames.substring(0, twoNames.length() - 1) + ",\"owner\":null}")) {
      String id = conflictFirst(first, cell("[1,0,0]"), "[\"floor\",\"wall\"]");

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), first);
    }

    for (String coOwners : List.of("[]", "[\"wall\",\"wall\"]", "[\"Wall\"]")) {
      String id =
          conflictFirst(
              conflict("[0,0,0]", "[\"floor\",\"wall\"]"),
              coOwned(coOwners),
              "[\"floor\",\"wall\"]");

      assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage(), coOwners);
    }

    // A confirm cell has no `co_owners`.
    String coOwnedConfirm =
        confirm("[0,0,0]", FLOOR_OWNER).replace(",\"from\"", ",\"co_owners\":[\"wall\"],\"from\"");
    String id = conflictFirst(coOwnedConfirm, cell("[1,0,0]"), "[\"floor\",\"wall\"]");

    assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage());
  }

  @Test
  void refusesCoOwnersOnAWriteCellWithNoOwner() throws IOException {
    // The co-owners own a cell beside its owner, so the schema gives none a cell with
    // no owner. The manifest's roles are those of the owners the cells name, so only the schema
    // can refuse this plan at the stage it does.
    String unowned =
        cell("[1,0,0]", NO_OWNER).replace(",\"from\"", ",\"co_owners\":[\"wall\"],\"from\"");
    String id =
        conflictFirst(conflict("[0,0,0]", "[\"floor\",\"wall\"]"), unowned, "[\"floor\",\"wall\"]");

    assertEquals(PlanReading.Stage.SCHEMA, refusal(id).stage());
  }

  // The reason the plan is refused with when the cell file holds the cell given first and then the
  // floor's second cell.
  private String reasonOfFirstCell(String first) throws IOException {
    String id = reseal("cells/c.0.0.json", "[" + first + "," + cell("[1,0,0]") + "]");

    var refused = refusal(id);

    assertEquals(PlanReading.Stage.SCHEMA, refused.stage(), first);

    return refused.reason();
  }

  @Test
  void namesTheMemberOfACellThatIsNeitherOfAKindNorAString() throws IOException {
    String erase = cell("[0,0,0]").replace("\"write\"", "\"erase\"");
    String numbered = cell("[0,0,0]").replace("\"write\"", "7");

    assertEquals(
        "cells/c.0.0.json /0/kind must be write, clear, confirm or conflict",
        reasonOfFirstCell(erase));
    assertEquals("cells/c.0.0.json /0/kind must be a string", reasonOfFirstCell(numbered));
  }

  @Test
  void namesTheOwnerOfAConfirmCellThatHasNone() throws IOException {
    assertEquals(
        "cells/c.0.0.json /0/owner must be an owner",
        reasonOfFirstCell(confirm("[0,0,0]", NO_OWNER)));
  }

  @Test
  void readsTheOwnerOfAConfirmCellBeforeItsFrom() throws IOException {
    String noFromProperties = confirm("[0,0,0]", NO_OWNER).replace(",\"properties\":{}", "");

    assertEquals("cells/c.0.0.json /0/owner must be an owner", reasonOfFirstCell(noFromProperties));
  }

  @Test
  void checksTheMembersOfACellsKindBeforeItsPosition() throws IOException {
    String extraMember = cell("[0,0]").replace(",\"from\"", ",\"extra\":1,\"from\"");

    assertEquals(
        "cells/c.0.0.json /0/extra is not a member of its object", reasonOfFirstCell(extraMember));
  }

  @Test
  void namesTheCoOwnersOfAWriteCellThatHasNoOwner() throws IOException {
    String unowned =
        cell("[0,0,0]", NO_OWNER).replace(",\"from\"", ",\"co_owners\":[\"wall\"],\"from\"");

    assertEquals(
        "cells/c.0.0.json /0/co_owners must be absent from a cell with no owner",
        reasonOfFirstCell(unowned));
  }

  @Test
  void namesTheToOfAWriteCellThatIsAir() throws IOException {
    String writeToAir = cell("[0,0,0]").replace(",\"to\":" + STONE, ",\"to\":" + AIR);

    assertEquals(
        "cells/c.0.0.json /0/to must not be air, which a clear cell writes",
        reasonOfFirstCell(writeToAir));
  }

  @Test
  void namesTheContendersOfAConflictCellThatHasTooFew() throws IOException {
    assertEquals(
        "cells/c.0.0.json /0/elements must hold at least 2 elements",
        reasonOfFirstCell(conflict("[0,0,0]", "[\"floor\"]")));
  }

  @Test
  void readsACellsMembersInTheOrderPositionOwnerThenContent() throws IOException {
    String badAt = "[0,0]";
    String badOwner = "{\"element\":\"floor\"}";
    String badFrom = "{\"block\":\"minecraft:air\"}";
    String badCoOwners = ",\"co_owners\":[],\"from\"";

    // The position is read before the owner, the owner before the content it holds.
    assertEquals(
        "cells/c.0.0.json /0/at must be a position of three integers",
        reasonOfFirstCell(cell(badAt, badOwner).replace(AIR, badFrom)));
    assertEquals(
        "cells/c.0.0.json /0/owner must have the member role",
        reasonOfFirstCell(cell("[0,0,0]", badOwner).replace(AIR, badFrom)));
    // The co-owners are read before the owner object that holds them.
    assertEquals(
        "cells/c.0.0.json /0/co_owners must hold at least 1 elements",
        reasonOfFirstCell(cell("[0,0,0]", badOwner).replace(",\"from\"", badCoOwners)));
    // The owner is read before the content, a confirm cell's included.
    assertEquals(
        "cells/c.0.0.json /0/owner must have the member role",
        reasonOfFirstCell(confirm("[0,0,0]", badOwner).replace(",\"properties\":{}", "")));
    // And before a clear cell's content, which a clear cell reads on its own.
    assertEquals(
        "cells/c.0.0.json /0/owner must have the member role",
        reasonOfFirstCell(clear("[0,0,0]", badOwner).replace(STONE, badFrom)));
  }

  @Test
  void readsAWriteCellsFromBeforeItsTo() throws IOException {
    String badFrom = cell("[0,0,0]").replace(AIR, "{\"block\":\"minecraft:air\"}");
    String bothBad = badFrom.replace(",\"to\":" + STONE, ",\"to\":" + AIR);

    assertEquals(
        "cells/c.0.0.json /0/from must have the member properties", reasonOfFirstCell(bothBad));
  }

  @Test
  void checksAWriteCellsContentBeforeRefusingAnUnlistedOwner() throws IOException {
    String unlistedOwner = "{\"element\":\"wall\",\"role\":\"core:base\"}";
    String badFrom = cell("[0,0,0]", unlistedOwner).replace(AIR, "{\"block\":\"minecraft:air\"}");

    String reason = reasonOfFirstCell(badFrom);

    assertEquals("cells/c.0.0.json /0/from must have the member properties", reason);
  }

  @Test
  void givesTheOwnerOfAConfirmCellAmongTheOwnersWithItsCoOwnersNone() throws IOException {
    String id = adoptFirst(confirm("[0,0,0]", FLOOR_OWNER));

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));

    assertEquals(
        Map.of(
            new Position(0, 0, 0),
            new PlanCell.Owner("floor", PlanCell.Role.BASE),
            new Position(1, 0, 0),
            new PlanCell.Owner("floor", PlanCell.Role.BASE)),
        accepted.cells().owners());
    assertEquals(Map.of(), accepted.cells().coOwners());
  }

  @Test
  void givesAnOwnerTheRoleTheManifestDeclaresForIt() throws IOException {
    String id =
        resealManifest(Map.of("roles", "{\"core:base\":{\"class\":\"edge\",\"scoped\":true}}"));

    var accepted = assertInstanceOf(PlanReading.Accepted.class, read(id));
    var edge = new PlanCell.Role("core:base", "edge", true);

    assertEquals(Map.of("core:base", edge), accepted.declared().roles());
    assertEquals(
        Map.of(
            new Position(0, 0, 0),
            new PlanCell.Owner("floor", edge),
            new Position(1, 0, 0),
            new PlanCell.Owner("floor", edge)),
        accepted.cells().owners());
  }

  @Test
  void namesTheFirstElementACellNamesThatTheManifestDoesNotList() throws IOException {
    // The conflict cell comes first, so its contender `gate` is named before the write cell's
    // co-owner `wall`.
    String id =
        conflictFirst(
            conflict("[0,0,0]", "[\"gate\",\"floor\"]"), coOwned("[\"wall\"]"), "[\"floor\"]");

    var refused = refusal(id);

    assertEquals(PlanReading.Stage.CELLS, refused.stage());
    assertEquals("a cell names gate, no element", refused.reason());
  }

  @Test
  void namesTheElementsACellNamesInTheOrderOfTheCellsNotInCodePointOrder() throws IOException {
    // `zed` is named by the first cell and `gate` by the second, so that the order of the cells
    // and the order of the names disagree.
    String first = cell("[0,0,0]").replace(",\"from\"", ",\"co_owners\":[\"zed\"],\"from\"");
    String id = reseal("cells/c.0.0.json", "[" + first + "," + coOwned("[\"gate\"]") + "]");

    assertEquals("a cell names zed, no element", refusal(id).reason());
  }

  @Test
  void readsEveryCellFileBeforeCheckingTheElementsACellNames() throws IOException {
    String start = planId;
    String coOwnedByGate = "[" + cell("[0,0,0]") + "," + coOwned("[\"gate\"]") + "]";
    String contendedByGate = "[" + conflict("[0,0,0]", "[\"gate\",\"floor\"]") + "]";

    // An element that a cell names and the manifest does not list is no refusal until every cell
    // file has been read, whether a co-owner or a conflict's contender names it.
    for (String unlisted : List.of(coOwnedByGate, contendedByGate)) {
      planId = start;
      planId = reseal("cells/c.0.0.json", unlisted);
      var schema = refusal(reseal("cells/c.1.0.json", "[" + cell("[16,0]") + "]"));

      assertEquals(PlanReading.Stage.SCHEMA, schema.stage(), unlisted);
      assertEquals(
          "cells/c.1.0.json /0/at must be a position of three integers", schema.reason(), unlisted);
    }
  }

  @Test
  void readsAFilesCellsAgainstTheSchemaBeforeCheckingTheirChunkAndOrder() throws IOException {
    // The first cell is outside the chunk, and the second breaks the schema.
    String id = reseal("cells/c.0.0.json", "[" + cell("[99,0,0]") + "," + cell("[1,0]") + "]");

    var refused = refusal(id);

    assertEquals(PlanReading.Stage.SCHEMA, refused.stage());
    assertEquals("cells/c.0.0.json /1/at must be a position of three integers", refused.reason());
  }

  @Test
  void checksTheFirstFilesChunkBeforeReadingTheNextFilesCells() throws IOException {
    planId = reseal("cells/c.0.0.json", "[" + cell("[16,0,0]") + "]");
    String id = reseal("cells/c.1.0.json", "[" + cell("[16,0]") + "]");

    var refused = refusal(id);

    assertEquals(PlanReading.Stage.CELLS, refused.stage());
    assertEquals("cells/c.0.0.json holds a cell outside its chunk", refused.reason());
  }

  @Test
  void checksTheElementsACellNamesBeforeWhoOwnsIt() throws IOException {
    // The second cell is owned by `wall`, which the manifest does not list, and has the unlisted
    // co-owner `gate`. The co-owner is named first, though the owner's own element is wrong too.
    String wall = "{\"element\":\"wall\",\"role\":\"core:base\"}";
    String ownedByWall =
        cell("[1,0,0]", wall).replace(",\"from\"", ",\"co_owners\":[\"gate\"],\"from\"");

    var refused =
        refusal(reseal("cells/c.0.0.json", "[" + cell("[0,0,0]") + "," + ownedByWall + "]"));

    assertEquals(PlanReading.Stage.CELLS, refused.stage());
    assertEquals("a cell names gate, no element", refused.reason());
  }

  @Test
  void namesWhatAnOwnerOrTheManifestsRolesGetWrongAtTheCellsStage() throws IOException {
    String wall = "{\"element\":\"wall\",\"role\":\"core:base\"}";
    String trim = "{\"element\":\"floor\",\"role\":\"test:trim\"}";
    String wallTrim = "{\"element\":\"wall\",\"role\":\"test:trim\"}";
    var unowned = "[" + cell("[0,0,0]", NO_OWNER) + "," + cell("[1,0,0]", NO_OWNER) + "]";

    assertEquals(
        "a cell is owned by wall, no element",
        refusal(reseal("cells/c.0.0.json", cells(wall))).reason());
    // The element is checked before the role of the same owner.
    assertEquals(
        "a cell is owned by wall, no element",
        refusal(reseal("cells/c.0.0.json", cells(wallTrim))).reason());
    assertEquals(
        "a cell is owned under test:trim, no listed role",
        refusal(reseal("cells/c.0.0.json", cells(trim))).reason());
    assertEquals(
        "the manifest lists a role no owner names",
        refusal(reseal("cells/c.0.0.json", unowned)).reason());
  }

  @Test
  void namesTheFirstOwnerInCellOrderWhoseElementOrRoleTheManifestDoesNotList() throws IOException {
    String trim = "{\"element\":\"floor\",\"role\":\"test:trim\"}";
    String wall = "{\"element\":\"wall\",\"role\":\"core:base\"}";
    String ownedByWall = "[" + cell("[0,0,0]", trim) + "," + cell("[1,0,0]", wall) + "]";
    String ownedUnderTrim = "[" + cell("[0,0,0]", wall) + "," + cell("[1,0,0]", trim) + "]";

    // The owner of the first cell is named, whichever of its element and role is wrong.
    assertEquals(
        "a cell is owned under test:trim, no listed role",
        refusal(reseal("cells/c.0.0.json", ownedByWall)).reason());
    assertEquals(
        "a cell is owned by wall, no element",
        refusal(reseal("cells/c.0.0.json", ownedUnderTrim)).reason());
  }

  @Test
  void namesAnElementACellNamesBeforeAnOwnerWhoseRoleTheManifestDoesNotList() throws IOException {
    String trim = "{\"element\":\"floor\",\"role\":\"test:trim\"}";
    String id =
        reseal("cells/c.0.0.json", "[" + cell("[0,0,0]", trim) + "," + coOwned("[\"gate\"]") + "]");

    assertEquals("a cell names gate, no element", refusal(id).reason());
  }

  @Test
  void readsEveryCellFileBeforeCheckingWhoOwnsACell() throws IOException {
    String wall = "{\"element\":\"wall\",\"role\":\"core:base\"}";
    String start = planId;

    // A cell file later in path order that breaks its schema, or holds a cell outside its chunk,
    // is refused before the owner of the first file's cell.
    planId = reseal("cells/c.0.0.json", cells(wall));
    var schema = refusal(reseal("cells/c.1.0.json", "[" + cell("[16,0]") + "]"));

    assertEquals(PlanReading.Stage.SCHEMA, schema.stage());
    assertEquals("cells/c.1.0.json /0/at must be a position of three integers", schema.reason());

    planId = start;
    planId = reseal("cells/c.0.0.json", cells(wall));
    var outside = refusal(reseal("cells/c.1.0.json", "[" + cell("[0,0,0]") + "]"));

    assertEquals(PlanReading.Stage.CELLS, outside.stage());
    assertEquals("cells/c.1.0.json holds a cell outside its chunk", outside.reason());
  }

  @Test
  void readsReleasesBeforeCheckingThatReleasedThroughGoesWithThem() throws IOException {
    var backwards = refusal(resealManifest(Map.of("releases", "[\"wall\",\"gate\"]")));
    var alone = refusal(resealManifest(Map.of("releases", "[\"gate\"]")));
    var orphan = refusal(resealManifest(Map.of("released_through", "4")));
    // The together-or-not check comes before the range of `released_through`.
    var orphanOutOfRange = refusal(resealManifest(Map.of("released_through", "0")));

    assertEquals(
        "manifest.json /releases/1 must come after the name before it in code point order",
        backwards.reason());
    assertEquals(
        "manifest.json the file has released_through exactly when it has releases", alone.reason());
    assertEquals(
        "manifest.json the file has released_through exactly when it has releases",
        orphan.reason());
    assertEquals(
        "manifest.json the file has released_through exactly when it has releases",
        orphanOutOfRange.reason());
  }

  @Test
  void namesTheOrderEachListOfThePlanBreaks() throws IOException {
    var elements = refusal(resealManifest(Map.of("elements", "[\"wall\",\"floor\"]")));
    var dataFiles =
        refusal(resealManifest(Map.of("data_files", "[\"data/b.txt\",\"data/a.txt\"]")));
    var views =
        refusal(
            reseal(
                "views.json",
                "{\"views\":["
                    + view("hall", "\"top\"", BOX)
                    + ","
                    + view("aerial", "\"top\"", BOX)
                    + "]}"));
    var downgrades =
        refusal(
            reseal(
                "downgrades.json",
                "{\"downgrades\":["
                    + downgrade("floor", "AE4171", "r")
                    + ","
                    + downgrade("floor", "AE4170", "r")
                    + "]}"));

    assertEquals(
        "manifest.json /elements/1 must come after the name before it in code point order",
        elements.reason());
    assertEquals(
        "manifest.json /data_files/1 must come after the path before it in code point order",
        dataFiles.reason());
    assertEquals(
        "views.json /views/1 must follow the entry before it in order of name", views.reason());
    assertEquals(
        "downgrades.json /downgrades/1 must follow the entry before it in order of element and"
            + " then code",
        downgrades.reason());
  }

  @Test
  void namesTheOptionalManifestMembersThatAreOutOfRange() throws IOException {
    var margin = refusal(resealManifest(Map.of("rule_margin", "17")));
    var through =
        refusal(resealManifest(Map.of("releases", "[\"gate\"]", "released_through", "0")));
    // The roles are no object either, so the data files are read before them.
    var dataFiles = refusal(resealManifest(Map.of("data_files", "[]", "roles", "[]")));

    assertEquals("manifest.json /rule_margin must be from 1 to 16", margin.reason());
    assertEquals(
        "manifest.json /released_through must be from 1 to 999999999999", through.reason());
    assertEquals("manifest.json /data_files must hold at least 1 elements", dataFiles.reason());
  }

  @Test
  void givesNoSupportForABlockTheRegistryDoesNotList() throws IOException {
    // The plan is accepted: the registry is held to its schema alone, and a block it leaves out
    // has no support rule to apply.
    write(
        "tuft.ae",
        """
        cells tuft {
          box = {
            min = [2, 1, 0]
            max = [2, 1, 0]
          }
          block = "minecraft:grass"
        }
        """);

    planId = plan(FLOOR, PlanData.supported());

    var listed = assertInstanceOf(PlanReading.Accepted.class, read(planId));

    assertEquals(List.of(new Position(2, 0, 0)), listed.supports().whole());

    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    blocks.remove("minecraft:grass");
    var unlisted = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    String registry = new String(unlisted.toBytes(), StandardCharsets.UTF_8);

    var accepted =
        assertInstanceOf(PlanReading.Accepted.class, read(reseal("registry.json", registry)));

    assertEquals(List.of(), accepted.supports().whole());
  }
}
