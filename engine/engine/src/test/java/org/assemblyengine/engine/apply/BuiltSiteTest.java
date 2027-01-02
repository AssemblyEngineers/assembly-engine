package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a site of built elements does on the real path: the planner, the applier, the check
/// and the judgment of drift, with the masks of the vanilla block pack that the site locks. The
/// conformance runs build the family declarations and the receipts' walk themselves, so a mask the
/// planner fails to read, or one the judgment lends to a record it should not, shows only here. The
/// sandbox is scripted and its world is a [WorldImage], so no game runs.
class BuiltSiteTest {
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final SnapshotBox BOX = new SnapshotBox("minecraft:overworld", 0, 0, 1, 1);
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Path VANILLA =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "vanilla-lines");
  private static final Info.Settings SETTINGS =
      new Info.Settings(3, "daily at 04:00", Map.of(), true, false, true);
  private static final Position BUILT = new Position(2, 0, 2);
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

  // The connections the game owns, which the vanilla pack masks, so only `east` varies here.
  private static Content fence(boolean east) {
    return new Content.Plain(
        "minecraft:oak_fence",
        Map.of(
            "east", String.valueOf(east),
            "north", "false",
            "south", "false",
            "west", "false",
            "waterlogged", "false"));
  }

  private static String cells(String name, int x, int z, String block, boolean adopt) {
    return """
    cells %s {
      box = {
        min = [%d, 0, %d]
        max = [%d, 0, %d]
      }
      block = "%s"%s
    }
    """
        .formatted(name, x, z, x, z, block, adopt ? "\n  adopt = in_place" : "");
  }

  @TempDir Path site;

  private ScriptedMod sandbox;
  private WorldImage world;
  private long tick = 1728000;
  private int receipts;

  @BeforeEach
  void aSandboxOfAirAndASiteThatLocksTheVanillaPack() throws IOException {
    sandbox = new ScriptedMod();
    write("site.ae", SITE);
    write(
        "servers.json",
        """
        {
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["%s"]}
        }
        """
            .formatted(sandbox.port(), JsonPaths.inString(site.toString())));

    Files.copy(VANILLA.resolve("ae.lock"), site.resolve("ae.lock"));
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    try (var jars = Files.list(VANILLA.resolve(".ae/components"))) {
      for (Path jar : jars.toList()) {
        Files.copy(jar, components.resolve(jar.getFileName()));
      }
    }

    var run = new SnapshotChunk.Run(0, 256 * 16);
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(AIR), List.of(run));
    var air =
        new Snapshot(
            "minecraft:overworld", tick, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    world = new WorldImage(air);

    byte[] registry = Files.readAllBytes(StoredNames.first(VANILLA.resolve(".ae/registry")));
    sandbox.on("GET /v1/info", info()).on("GET /v1/registry", answer(registry));
  }

  @AfterEach
  void stopTheSandbox() {
    sandbox.close();
  }

  private void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  private static Reply answer(byte[] body) {
    return new Reply(200, new String(body, StandardCharsets.UTF_8));
  }

  private static Reply info() {
    var dimension = new Info.Dimension("minecraft:overworld", 0, 256);
    var info =
        new Info(
            "0.1.0",
            "1.20.1",
            1728000,
            List.of(dimension),
            0,
            ScratchBox.Absent.NONE,
            SETTINGS,
            Info.PROTOCOL_WITHOUT_PREDICTED);
    return answer(info.toBytes());
  }

  // Serves the world as it is now and fetches it as `ae fetch` does, a little later than the last
  // thing that happened, and returns the digest the answer is stored under.
  private String fetchSnapshot() throws IOException {
    tick += 100;
    sandbox.on("GET /v1/snapshot", answer(world.snapshot(tick).toBytes()));
    var outcome =
        new SnapshotStore(site)
            .fetchSnapshot("servers.json", "sandbox", BOX)
            .map(FetchedSnapshot::path);
    return digestOf(((Outcome.Done<String>) outcome).value());
  }

  private String fetchRegistry() throws IOException {
    var outcome = new SnapshotStore(site).fetchRegistry("servers.json", "sandbox");
    return digestOf(((Outcome.Done<String>) outcome).value());
  }

  private static String digestOf(String path) {
    return path.substring(path.lastIndexOf('/') + 1, path.length() - ".json".length());
  }

  private Planned plan() throws IOException {
    var outcome =
        new Planner(site, BUILD)
            .plan(new DigestPrefix(fetchSnapshot()), new DigestPrefix(fetchRegistry()));
    return (Planned) assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value();
  }

  private PlanReading.Accepted read(String planId) throws IOException {
    return switch (PlanReader.read(site, planId)) {
      case Reading.Accepted(var value) -> value;
      case Reading.Refused(var refusal) -> throw new AssertionError(refusal);
    };
  }

  private static long written(PlanReading.Accepted plan) {
    return plan.cells().units().stream().mapToLong(List::size).sum();
  }

  // The code and cause of each finding, such as `AE5007 nothing_written`.
  private static List<String> described(List<Finding> findings) {
    var lines = new ArrayList<String>();
    findings.forEach(finding -> lines.add(finding.code().text() + " " + finding.cause().text()));
    return lines;
  }

  // The names of the elements the plan calls finished.
  private static List<String> finished(Planned plan) {
    return plan.unchanged().stream()
        .map(finding -> assertInstanceOf(Finding.Named.class, finding).name())
        .toList();
  }

  // Applies a plan until the sandbox says its transaction is done, executes the request it was sent
  // on the world, and leaves the world as the apply made it.
  private ApplyOutcome.Applied land(String planId) throws IOException {
    long cells = written(read(planId));
    receipts++;
    String key = planId + ":r-" + String.format("%012d", receipts);
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    tick += 1;
    var state = new TransactionState(key, request, cells, cells, new Progress.Done(tick + 3));
    sandbox.on(
        "POST /v1/transactions",
        new Reply(202, new String(state.toBytes(), StandardCharsets.UTF_8)));
    int before = sandbox.posted().size();

    ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);
    var applied = assertInstanceOf(ApplyOutcome.Applied.class, outcome, outcome.toString());

    TransactionRequest posted =
        switch (TransactionRequest.read(sandbox.posted().get(before))) {
          case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
          case Parsed.Invalid<TransactionRequest> invalid ->
              throw new AssertionError("the posted request is invalid: " + invalid);
        };
    world.execute(posted);
    tick += 10;
    return applied;
  }

  private DiffOutcome diff() throws IOException {
    return new DriftJudge(site).diff(new DigestPrefix(fetchSnapshot()));
  }

  @Test
  void aBuiltFenceTheGameConnectedIsInPlaceSoTheNeighborAppliesAndAFullyBuiltSiteIsEmpty()
      throws IOException {
    write("built.ae", cells("built", 2, 2, "minecraft:oak_fence", false));
    write("edit.ae", cells("edit", 9, 9, "minecraft:stone", false));
    world.set(BUILT, fence(true));

    // The plan predicts `east` false for the lone fence and the world holds true: the pack masks
    // the connection, so the fence is in place, warns and is not written.
    Planned planned = plan();
    assertEquals(List.of("AE5007 nothing_written"), described(planned.findings()));
    assertFalse(read(planned.planId()).blocking());
    assertEquals(1, written(read(planned.planId())));

    ApplyOutcome.Applied applied = land(planned.planId());
    assertEquals(1, applied.cells());
    assertEquals(fence(true), world.at(BUILT));
    Verification verdict =
        new Verifier(site).verify(applied.receiptId(), new DigestPrefix(fetchSnapshot()));
    assertEquals(new Verification.Landed(planned.planId(), List.of()), verdict);
    assertEquals(new DiffOutcome.Agrees(1), diff());

    // Every element is built now, so the plan passes and apply has nothing to do.
    Planned again = plan();
    assertEquals(
        List.of("AE5007 nothing_written", "AE5007 nothing_written"), described(again.findings()));
    // The first fence stood before its element did, so no build ever recorded that element.
    assertEquals(List.of("edit"), finished(again));
    assertFalse(read(again.planId()).blocking());
    assertEquals(0, written(read(again.planId())));
    int posted = sandbox.posted().size();
    ApplyOutcome refused = ApplyRequests.apply(site, again.planId(), "sandbox", ApplyMode.APPLY);
    var refusal = assertInstanceOf(ApplyOutcome.Refused.class, refused, refused.toString());
    assertEquals(List.of("AE5002 empty"), described(refusal.findings()));
    assertEquals(posted, sandbox.posted().size());
    assertTrue(Files.exists(site.resolve("receipts/r-000000000001/receipt.json")));
    assertFalse(Files.exists(site.resolve("receipts/r-000000000002")));
  }

  @Test
  void aFlipOfAMaskedPropertyIsNoDriftForAWrittenCellAndAnotherBlockIs() throws IOException {
    write("rail.ae", cells("rail", 4, 4, "minecraft:oak_fence", false));
    write("mark.ae", cells("mark", 12, 12, "minecraft:stone", false));
    Position rail = new Position(4, 0, 4);

    Planned planned = plan();
    assertEquals(List.of(), described(planned.findings()));
    land(planned.planId());
    assertEquals(new DiffOutcome.Agrees(2), diff());

    // The game connects the fence, which the request's masks name.
    world.set(rail, fence(true));
    assertEquals(new DiffOutcome.Agrees(2), diff());

    world.set(rail, new Content.Plain("minecraft:stone", Map.of()));
    var drifted = assertInstanceOf(DiffOutcome.Drifted.class, diff());
    assertEquals(1, drifted.drifted());
  }

  @Test
  void aDoneRequestOfAnotherDimensionLendsNoMasksToARecordItsCellSharesCoordinatesWith()
      throws IOException {
    // The first receipt is a done request in the nether that has a cell at the same coordinates as
    // the cell adopted below, and masks that name the fence. The apply that follows reads the plan
    // of every receipt, so the site holds a readable plan for it.
    String foreignPlan = "p-6ba4a3ef5b17a951";
    DamagedPlans.copyTree(
        VANILLA.resolve(".ae/plans").resolve(foreignPlan),
        Files.createDirectories(site.resolve(".ae/plans").resolve(foreignPlan)));
    var connections = new Mask(List.of("east", "north", "south", "west"), List.of(), List.of());
    ReceiptStore.RequestBuilder nether =
        id ->
            new TransactionRequest(
                foreignPlan + ":" + id,
                "minecraft:the_nether",
                1728600,
                Map.of("minecraft:oak_fence", connections),
                List.of(List.of(new Cell(BUILT, AIR, fence(true)))));
    StoredReceipt foreign = IndexSites.done(site, foreignPlan, nether);
    IndexSites.merge(
        site,
        foreign,
        IndexSites.plan(foreignPlan, new ReceiptStore(site).request(foreign), "tunnel"));
    var cellsOfForeign = new ArrayList<Position>();
    ReceiptStore.Walked walked =
        new ReceiptStore(site).walk(foreign, cell -> cellsOfForeign.add(cell.at()));
    assertEquals("minecraft:the_nether", walked.dimension());
    assertEquals(List.of(BUILT), cellsOfForeign);
    assertTrue(walked.masks().containsKey("minecraft:oak_fence"));
    receipts = 1;

    // The second receipt, in the site's dimension, writes a neighbor and adopts the fence in
    // place, so its record has no request cell that could be matched and the first receipt is the
    // only one with a cell there.
    write("kept.ae", cells("kept", 2, 2, "minecraft:oak_fence", true));
    write("edit.ae", cells("edit", 9, 9, "minecraft:stone", false));
    world.set(BUILT, fence(true));
    Planned planned = plan();
    assertEquals(fence(true), read(planned.planId()).cells().confirms().getFirst().from());
    land(planned.planId());

    // The nether request masks `east`, but no request of this dimension wrote the cell, so the
    // flip is drift. The nether record is not read from this snapshot, and the drift outranks it.
    world.set(BUILT, fence(false));
    assertEquals(new DiffOutcome.Drifted(1, 2, List.of("r-000000000002"), 1), diff());
  }

  @Test
  void aCellAdoptedBesideAWriteKeepsWhatTheWorldHoldsAndNoRequestMasksItsRecord()
      throws IOException {
    write("kept.ae", cells("kept", 2, 2, "minecraft:oak_fence", true));
    write("edit.ae", cells("edit", 9, 9, "minecraft:stone", false));
    world.set(BUILT, fence(true));

    Planned planned = plan();
    assertEquals(List.of(), described(planned.findings()));
    PlanReading.Accepted plan = read(planned.planId());
    assertEquals(1, plan.cells().confirms().size());
    assertEquals(fence(true), plan.cells().confirms().getFirst().from());

    ApplyOutcome.Applied applied = land(planned.planId());
    assertEquals(1, applied.cells());
    assertEquals(new DiffOutcome.Agrees(2), diff());

    // No request wrote the adopted cell, so a flip of a property the pack masks is drift.
    world.set(BUILT, fence(false));
    var drifted = assertInstanceOf(DiffOutcome.Drifted.class, diff());
    assertEquals(1, drifted.drifted());
  }

  @Test
  void aRenamedBuiltElementReleasesItsOldNameOnceAndLeavesTheNextPlanEmpty() throws IOException {
    write("rail.ae", cells("rail", 4, 4, "minecraft:stone", false));
    land(plan().planId());
    assertEquals(new DiffOutcome.Agrees(1), diff());

    Files.delete(site.resolve("rail.ae"));
    write("road.ae", cells("road", 4, 4, "minecraft:stone", false));
    Planned renamed = plan();
    assertEquals(List.of("AE5007 nothing_written"), described(renamed.findings()));
    assertEquals(List.of(), finished(renamed));
    PlanReading.Accepted plan = read(renamed.planId());
    assertFalse(plan.blocking());
    assertEquals(0, written(plan));
    assertEquals(List.of("rail"), plan.releases().names());

    int posted = sandbox.posted().size();
    ApplyOutcome outcome = ApplyRequests.apply(site, renamed.planId(), "sandbox", ApplyMode.APPLY);
    var applied = assertInstanceOf(ApplyOutcome.Applied.class, outcome, outcome.toString());
    assertEquals(0, applied.cells());
    assertEquals(posted, sandbox.posted().size());
    assertEquals(new DiffOutcome.Agrees(0), diff());

    // Released names retain their identifiers, but no live records remain to release again.
    Planned later = plan();
    assertEquals(List.of("AE5007 nothing_written"), described(later.findings()));
    PlanReading.Accepted empty = read(later.planId());
    assertFalse(empty.blocking());
    assertEquals(0, written(empty));
    assertEquals(List.of(), empty.releases().names());

    String manifest =
        Files.readString(
            site.resolve(".ae/plans").resolve(later.planId()).resolve("manifest.json"),
            StandardCharsets.UTF_8);
    assertFalse(manifest.contains("\"releases\""), manifest);
    assertFalse(manifest.contains("\"released_through\""), manifest);

    var store = new ReceiptStore(site);
    Reading<List<StoredReceipt>> before = store.read();
    assertInstanceOf(Reading.Accepted.class, before);

    ApplyOutcome again = ApplyRequests.apply(site, later.planId(), "sandbox", ApplyMode.APPLY);
    var refused = assertInstanceOf(ApplyOutcome.Refused.class, again, again.toString());
    assertEquals(List.of("AE5002 empty"), described(refused.findings()));
    assertEquals(before, store.read());
    assertEquals(posted, sandbox.posted().size());
    assertEquals(new DiffOutcome.Agrees(0), diff());
  }
}
