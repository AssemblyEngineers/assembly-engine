package org.assemblyengine.engine.apply;

import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.core.ContentEquality.GameChange;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.TestManifests;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the check that a build landed, from a snapshot fetched after the apply to the verdict, on
/// the engine's own harness: a scripted sandbox that serves a snapshot and a registry dump, takes
/// the transaction `ae apply` sends and answers `done`, and then serves the world that transaction
/// makes. The world is a [WorldImage] that executes the posted request on a copy of the fetched
/// snapshot, so the snapshot fetched after the apply holds exactly what the apply sent. No game
/// server runs, and nothing is written to any world except through the transaction of an applied
/// plan.
class VerifierTest {
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final SnapshotBox BOX = new SnapshotBox("minecraft:overworld", 0, 0, 1, 1);
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());
  // The block the plan wrote, with a property the plan did not set.
  private static final Content WET_STONE =
      new Content.Plain("minecraft:stone", Map.of("waterlogged", "true"));
  private static final Position FLOOR = new Position(1, 0, 0);
  // On the snapshot's lowest layer, which is ground, so the post does not float.
  private static final Position POST = new Position(5, 0, 5);
  private static final Position SHELF = new Position(8, 1, 8);
  private static final Position BEAM = new Position(8, 0, 8);
  private static final Info.Settings SETTINGS =
      new Info.Settings(3, "daily at 04:00", Map.of(), true, false, true);
  private static final String ENGINE = "org/assemblyengine/engine/";
  private static final Path LOCKED =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "check", "landed-component-locked", "site");
  // The lowering fixtures' site, which locks the component with the `reader` element kind.
  private static final Path SHAPES_BASE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site");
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
  private static final String FLOOR_ELEMENT =
      """
      cells floor {
        box = {
          min = [0, 0, 0]
          max = [1, 0, 0]
        }
        block = "minecraft:stone"
      }
      """;
  private static final String POST_ELEMENT =
      """
      cells post {
        box = {
          min = [5, 0, 5]
          max = [5, 0, 5]
        }
        block = "minecraft:stone"
      }
      """;
  private static final String SHELF_ELEMENT =
      """
      cells shelf {
        box = {
          min = [8, 1, 8]
          max = [8, 1, 8]
        }
        block = "minecraft:stone"
      }
      """;

  /// An apply that reached `done`, and the snapshot fetched after it.
  private record Landing(String planId, String receiptId, WorldImage world, String snapshot) {}

  @TempDir Path site;

  private ScriptedMod sandbox;
  private ScriptedMod live;
  private Snapshot before;

  @BeforeEach
  void aSandboxOfAirAndASiteOfTwoElements() throws IOException {
    sandbox = new ScriptedMod();
    live = new ScriptedMod();

    write("site.ae", SITE);
    write("floor.ae", FLOOR_ELEMENT);
    write("post.ae", POST_ELEMENT);
    write(
        "servers.json",
        """
        {
          "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
        }
        """
            .formatted(live.port(), sandbox.port()));

    before = filled("minecraft:overworld", 0, AIR, 1728000);
    var none = new Registry.States(Map.of(), Map.of());
    var registry =
        new Registry(
            "1.20.1",
            Map.of("minecraft", "1.20.1"),
            Map.of(
                "minecraft:air", family(none),
                "minecraft:dirt", family(none),
                "minecraft:stone", family(none)));

    live.on("GET /v1/info", info());
    sandbox
        .on("GET /v1/info", info())
        .on("GET /v1/registry", answer(registry.toBytes()))
        .on("GET /v1/snapshot", answer(before.toBytes()));
  }

  @AfterEach
  void stopTheMods() {
    sandbox.close();
    live.close();
  }

  private void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    String folder = JsonPaths.inString(site.toString());
    Files.writeString(file, content.replace("{site}", folder), StandardCharsets.UTF_8);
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

  // A snapshot of chunk (0, 0), 16 layers from `minY` up, every cell of which holds `content`.
  private static Snapshot filled(String dimension, long minY, Content content, long tick) {
    var run = new SnapshotChunk.Run(0, 256 * 16);
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(content), List.of(run));
    return new Snapshot(dimension, tick, minY, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }

  // The world of `filled` air, two chunks along x.
  private static Snapshot twoChunks() {
    var run = new SnapshotChunk.Run(0, 256 * 16);
    var near = new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(AIR), List.of(run));
    var far = new SnapshotChunk.Ok(new ChunkPos(1, 0), List.of(AIR), List.of(run));
    return new Snapshot(
        "minecraft:overworld", 1728000, 0, 16, new Snapshot.Area(0, 0, 2, 1), List.of(near, far));
  }

  private static void deleteTree(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  // Every file and directory of the site by its path, a directory with a `/` after it and a file
  // with the fingerprint of its bytes.
  private Map<String, String> siteFiles() throws IOException {
    var files = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (Path path : paths.toList()) {
        String relative = site.relativize(path).toString().replace('\\', '/');
        if (Files.isDirectory(path)) {
          files.put(relative + "/", "");
        } else {
          files.put(relative, Fingerprint.of(Files.readAllBytes(path)).text());
        }
      }
    }
    return files;
  }

  // Fetches from the sandbox as `ae fetch` does and returns the digest the answer is stored under.
  private String fetchSnapshot() throws IOException {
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

  // Stores a snapshot in the snapshot directory under its digest, as a copy of a fetched one.
  private String storeCopy(Snapshot snapshot) throws IOException {
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    write(StoredKind.SNAPSHOT.path(digest), new String(bytes, StandardCharsets.UTF_8));
    return digest;
  }

  // Fetches the sandbox, plans the site, applies the plan until the transaction is done, executes
  // the posted request on a copy of the fetched snapshot and has the sandbox serve that copy.
  private Landing land() throws IOException {
    return land(plan(), "r-000000000001", new WorldImage(before));
  }

  // Fetches the sandbox and plans the site against what it serves.
  private Planned plan() throws IOException {
    String fetched = fetchSnapshot();
    String registry = fetchRegistry();
    var outcome =
        new Planner(site, BUILD).plan(new DigestPrefix(fetched), new DigestPrefix(registry));
    return ((Outcome.Done<Planned>) outcome).value();
  }

  // Applies the plan as the receipt, executes the posted request on the world and has the sandbox
  // serve the world that makes.
  private Landing land(Planned planned, String receiptId, WorldImage world) throws IOException {
    String planId = planned.planId();
    sandbox.on(
        "POST /v1/transactions",
        transaction(planId, receiptId, cells(planId), new Progress.Done(1728003)));

    var applied = assertInstanceOf(ApplyOutcome.Applied.class, apply(planId));

    world.execute(lastPosted());
    sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728100).toBytes()));
    return new Landing(planId, applied.receiptId(), world, fetchSnapshot());
  }

  // Rolls the landing's receipt back and executes the posted request on its world.
  private void rollBack(Landing landing, String rollbackId) throws IOException {
    sandbox.on(
        "POST /v1/transactions",
        transaction(
            landing.planId(), rollbackId, cells(landing.planId()), new Progress.Done(1728300)));

    assertInstanceOf(
        RollbackOutcome.RolledBack.class,
        new Rollbacker(site).rollBack(landing.receiptId(), "servers.json", "sandbox"));

    landing.world().execute(lastPosted());
  }

  private long cells(String planId) throws IOException {
    return read(planId).cells().units().stream().mapToLong(List::size).sum();
  }

  private TransactionRequest lastPosted() {
    return switch (TransactionRequest.read(sandbox.posted().getLast())) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
      case Parsed.Invalid<TransactionRequest> invalid ->
          throw new AssertionError("the posted request is invalid: " + invalid);
    };
  }

  // Applies the plan the id names, which the applier takes as the digits after `p-`.
  private ApplyOutcome apply(String planId) throws IOException {
    return ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);
  }

  // The answer of the sandbox to the transaction of the plan, which writes `cells` cells.
  private static Reply transaction(String planId, long cells, Progress progress) {
    return transaction(planId, "r-000000000001", cells, progress);
  }

  private static Reply transaction(String planId, String receiptId, long cells, Progress progress) {
    String key = planId + ":" + receiptId;
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    var state = new TransactionState(key, request, cells, cells, progress);
    return new Reply(202, new String(state.toBytes(), StandardCharsets.UTF_8));
  }

  private Verification verify(String receiptId, String snapshot) throws IOException {
    return new Verifier(site).verify(receiptId, new DigestPrefix(snapshot));
  }

  // The code and cause of each finding of a verdict of not checked, in order, such as
  // `AE6010 unknown`.
  private static List<String> reasons(Verification verdict) {
    return assertInstanceOf(Verification.NotChecked.class, verdict).findings().stream()
        .map(finding -> finding.code().text() + " " + finding.cause().text())
        .toList();
  }

  private static Verification.Differs differences(
      Landing landing, long count, Verification verdict) {
    var differs = assertInstanceOf(Verification.Differs.class, verdict);
    assertEquals(landing.planId(), differs.planId());
    assertEquals(count, differs.cellsDiffering());
    return differs;
  }

  // The finding of a verdict of not checked when it has exactly one.
  private static Finding onlyFinding(Verification verdict) {
    List<Finding> findings = assertInstanceOf(Verification.NotChecked.class, verdict).findings();
    assertEquals(1, findings.size(), findings.toString());
    return findings.getFirst();
  }

  private PlanReading.Accepted read(String planId) throws IOException {
    return switch (PlanReader.read(site, planId)) {
      case org.assemblyengine.engine.reader.Reading.Accepted(var value) -> value;
      case org.assemblyengine.engine.reader.Reading.Refused(var refusal) ->
          throw new AssertionError(refusal);
    };
  }

  // Writes receipt r-000000000002 by hand: a rollback of the landing's receipt that failed, so the
  // store stays one the reader accepts and the apply receipt stays done.
  private void failedRollback(Landing landing) throws IOException {
    var reversed = new ArrayList<List<Cell>>();
    for (List<Cell> unit : read(landing.planId()).cells().units().reversed()) {
      reversed.add(
          unit.reversed().stream().map(c -> new Cell(c.at(), c.write(), c.expect())).toList());
    }

    String key = landing.planId() + ":r-000000000002";
    var request = new TransactionRequest(key, "minecraft:overworld", 1728500, Map.of(), reversed);
    long cells = reversed.stream().mapToLong(List::size).sum();
    var failure =
        new Failure(
            FailureCode.EXPECTATION_FAILED,
            "A cell does not hold the content the transaction expects.",
            List.of(new Place.AtCell(new Position(0, 0, 0))),
            0);
    String print = Fingerprint.of(request.toBytes()).text();
    var state =
        new TransactionState(
            key,
            new TransactionState.Request.Recorded(print),
            cells,
            0,
            new Progress.Failed(failure, 1728200, List.of()));
    String receipt =
        "{\"kind\":\"rollback\",\"plan_id\":\"%s\",\"receipt_id\":\"r-000000000002\",\"request\":\"%s\",\"result\":%s,\"rolls_back\":\"%s\",\"server\":\"sandbox\",\"state\":\"failed\"}"
            .formatted(
                landing.planId(),
                print,
                new String(state.toBytes(), StandardCharsets.UTF_8),
                landing.receiptId());

    write("receipts/r-000000000002/receipt.json", receipt);
    write(
        "receipts/r-000000000002/request.json",
        new String(request.toBytes(), StandardCharsets.UTF_8));
  }

  // The engine classes the class names in its constant pool, and those they name in turn: every
  // engine class its code can reach, whether or not a run reaches it.
  private static Set<String> reachedFrom(String start) throws IOException {
    var reached = new TreeSet<String>();
    var pending = new ArrayDeque<String>(List.of(start));
    while (!pending.isEmpty()) {
      String name = pending.pop();
      if (!reached.add(name)) {
        continue;
      }

      byte[] bytes;
      try (InputStream in =
          VerifierTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
        assertNotNull(in, name + ".class");
        bytes = in.readAllBytes();
      }

      for (PoolEntry entry : ClassFile.of().parse(bytes).constantPool()) {
        if (entry instanceof ClassEntry type) {
          // An array type is named by its descriptor, such as `[Ldev/...;`.
          String named = type.asInternalName().replaceFirst("^\\[+L", "").replaceFirst(";$", "");
          if (named.startsWith(ENGINE)) {
            pending.push(named);
          }
        }
      }
    }
    return reached;
  }

  @Test
  void aBuildThatLandedNamesNoCheckItDidNotRunAndLeavesTheSiteAsItWas() throws IOException {
    Landing landing = land();
    List<String> requests = sandbox.requests();
    Map<String, String> files = siteFiles();

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    // The verdict names the applied plan, and the physical-rule check ran and found nothing, so no
    // check is listed as not run.
    assertEquals(new Verification.Landed(landing.planId(), List.of()), verdict);
    // No server is asked and nothing is written, a plan included.
    assertEquals(requests, sandbox.requests());
    assertEquals(files, siteFiles());
  }

  // Merges a second apply receipt into the index that writes gravel over the cells, as a scoped
  // claim of `paint` under `shapes:glaze` when `claim` is true and as an unscoped write of `trim`
  // under `core:base` otherwise.
  private StoredReceipt wroteOver(Landing landing, boolean claim, Position... cells)
      throws IOException {
    StoredReceipt done = IndexSites.done(site, landing.planId(), gravelOver(landing, cells));
    TransactionRequest posted = new ReceiptStore(site).request(done);
    return IndexSites.merge(
        site,
        done,
        claim
            ? IndexSites.claiming(landing.planId(), posted, "paint", "shapes:glaze")
            : IndexSites.plan(landing.planId(), posted, "trim"));
  }

  // The request of an apply that writes gravel over stone at the cells.
  private static ReceiptStore.RequestBuilder gravelOver(Landing landing, Position... cells) {
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var gravel = new Content.Plain("minecraft:gravel", Map.of());
    return id ->
        new TransactionRequest(
            landing.planId() + ":" + id,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(Arrays.stream(cells).map(at -> new Cell(at, stone, gravel)).toList()));
  }

  // Rolls the receipt back as far as a stop can leave it before the unmerge: the rollback receipt
  // is `done` with no `index`, and the receipt is `rolled_back`.
  private void rolledBackNotUnmerged(StoredReceipt applied) throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared = store.prepareRollback(applied, "sandbox", 1728900, Map.of());
    long cells = prepared.request().cellCount();
    var state =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            cells,
            cells,
            new Progress.Done(3));
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(state));
    store.markRolledBack(applied, done);
  }

  @Test
  void aClaimWhoseRollbackIsDoneButNotUnmergedClaimsNothing() throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, new Content.Plain("minecraft:gravel", Map.of()));
    String copy = storeCopy(landing.world().snapshot(1728100));
    StoredReceipt claim = wroteOver(landing, true, FLOOR);

    assertEquals(
        new Verification.Landed(
            landing.planId(), List.of(), Optional.of(new Verification.Claims(1, 2))),
        verify(landing.receiptId(), copy));

    rolledBackNotUnmerged(claim);

    Verification verdict = verify(landing.receiptId(), copy);

    // The claim's record is still live, but its rollback is done, so the index is
    // behind the store and the cell is judged.
    differences(landing, 1, verdict);
  }

  @Test
  void aLaterWriteThatIsDoneButNotMergedLeavesNoCellClaimed() throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, new Content.Plain("minecraft:gravel", Map.of()));
    String copy = storeCopy(landing.world().snapshot(1728100));
    wroteOver(landing, true, FLOOR);
    // A later unscoped apply wrote the cell and a stop came before its merge, so the index still
    // shows receipt 1's record retained.
    IndexSites.done(site, landing.planId(), gravelOver(landing, FLOOR));

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void aClaimNeedsTheReceiptsOwnLiveRecordEvenWhenAScopedRecordIsThere() throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, new Content.Plain("minecraft:gravel", Map.of()));
    String copy = storeCopy(landing.world().snapshot(1728100));
    // An unscoped write retires receipt 1's record at the floor cell, and a claim after it holds a
    // scoped record there that retains the unscoped write's record and not receipt 1's.
    wroteOver(landing, false, FLOOR);
    wroteOver(landing, true, FLOOR);

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void aClaimedCellStaysInTheFootprintOfTheUnsupportedComponentRule() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();
    // A claim repaints the shelf and leaves alone the beam that holds it up.
    wroteOver(landing, true, SHELF);
    landing.world().set(BEAM, AIR);
    String dug = storeCopy(landing.world().snapshot(1728200));

    Verification verdict = verify(landing.receiptId(), dug);

    // The shelf is claimed, and still floats.
    assertEquals(new Verification.Floating(landing.planId(), 1), verdict);
  }

  @Test
  void aCellALaterScopedClaimRetainsIsNotJudgedAndTheRestIs() throws IOException {
    Landing landing = land();
    // The claim wrote gravel at the floor cell, so the world holds gravel where receipt 1 wrote
    // stone.
    landing.world().set(FLOOR, new Content.Plain("minecraft:gravel", Map.of()));
    String copy = storeCopy(landing.world().snapshot(1728100));

    differences(landing, 1, verify(landing.receiptId(), copy));

    wroteOver(landing, true, FLOOR);
    Map<String, String> files = siteFiles();

    Verification verdict = verify(landing.receiptId(), copy);

    // 1 of the 3 written cells is claimed, the other 2 hold.
    assertEquals(
        new Verification.Landed(
            landing.planId(), List.of(), Optional.of(new Verification.Claims(1, 2))),
        verdict);
    // The index is read and not written, and no lock file is left.
    assertEquals(files, siteFiles());

    // The rest of the cells are still judged.
    landing.world().set(POST, DIRT);
    String third = storeCopy(landing.world().snapshot(1728100));

    differences(landing, 1, verify(landing.receiptId(), third));
  }

  @Test
  void aReceiptWhoseCellsAreAllClaimedLandsWithNoCellJudged() throws IOException {
    Landing landing = land();
    var gravel = new Content.Plain("minecraft:gravel", Map.of());
    landing.world().set(new Position(0, 0, 0), gravel);
    landing.world().set(FLOOR, gravel);
    landing.world().set(POST, gravel);
    String copy = storeCopy(landing.world().snapshot(1728100));
    wroteOver(landing, true, new Position(0, 0, 0), FLOOR, POST);

    Verification verdict = verify(landing.receiptId(), copy);

    assertEquals(
        new Verification.Landed(
            landing.planId(), List.of(), Optional.of(new Verification.Claims(3, 0))),
        verdict);
  }

  @Test
  void aClaimedCellTheSnapshotDoesNotReadIsNeitherReadNorUnread() throws IOException {
    Landing landing = land();
    wroteOver(landing, true, new Position(0, 0, 0), FLOOR, POST);
    // The snapshot is of the nether, which reads none of the cells: they are claimed, so nothing
    // is unread, and only the dimension is wrong.
    String copy = storeCopy(filled("minecraft:the_nether", 0, DIRT, 1728100));

    Verification verdict = verify(landing.receiptId(), copy);

    assertEquals(List.of("AE6010 other_dimension"), reasons(verdict));
  }

  @Test
  void aCellALaterUnscopedWriteRetiredIsNotClaimed() throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, new Content.Plain("minecraft:gravel", Map.of()));
    String copy = storeCopy(landing.world().snapshot(1728100));
    // The later write retires receipt 1's record at the floor cell, so no live record of
    // receipt 1 is there for a claim to retain.
    wroteOver(landing, false, FLOOR);

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void anIndexTheReaderRefusesClaimsNothing() throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, new Content.Plain("minecraft:gravel", Map.of()));
    String copy = storeCopy(landing.world().snapshot(1728100));
    wroteOver(landing, true, FLOOR);
    // A change a stop left half put in place is an index a reader without the lock refuses
    write(".ae/index/pending.json", "{}");

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void checkingReachesNeitherThePlannerNorAnyComponentCode() throws IOException {
    Set<String> reached = reachedFrom(ENGINE + "apply/Verifier");

    // The walk reaches what the check does read, so it is not empty by mistake.
    assertTrue(reached.contains(ENGINE + "plan/directory/PlanReader"), reached.toString());
    assertTrue(reached.contains(ENGINE + "plan/ModelHash"), reached.toString());
    // Components are loaded only by the registry package, and planning only by the planner. Of the
    // registry the check reaches only the lock, to find the libraries whose design files it reads.
    assertTrue(reached.contains(ENGINE + "registry/LockedLibraries"), reached.toString());
    assertEquals(
        List.of(),
        reached.stream()
            .filter(name ->
                name.equals(ENGINE + "plan/Planner")
                    || (name.startsWith(ENGINE + "registry/")
                        && !name.equals(ENGINE + "registry/LockedLibraries")
                        && !name.equals(ENGINE + "registry/Lock")
                        && !name.startsWith(ENGINE + "registry/Lock$")))
            .toList());
  }

  @Test
  void aSiteThatLocksAComponentLandsWithoutLoadingIt() throws IOException {
    Landing landing = land();
    // The component's class initializer throws, so loading it would fault the check.
    for (String file :
        List.of(
            "ae.lock",
            ".ae/components/f7481a1de1c607c5c9275952849ce520cb090c74e99f0bb725201f10b508dfd4.jar")) {
      Path target = site.resolve(file);
      Files.createDirectories(target.getParent());
      Files.copy(LOCKED.resolve(file), target);
    }
    Map<String, String> files = siteFiles();

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    assertEquals(new Verification.Landed(landing.planId(), List.of()), verdict);
    assertEquals(files, siteFiles());
  }

  // Locks the lowering fixtures' component and adds its `reader` element `tablet`, whose `data`
  // member names `data/tablet.txt` and whose first byte picks stone (`a`) or dirt (`b`). The file
  // `data/spare.txt` is named by no member.
  private void readerSite(String tablet) throws IOException {
    write("site.ae", SITE.replace("  }\n}\n", "  }\n  uses = [\"fixture.shapes\"]\n}\n"));
    write(
        "reader.ae",
        """
        reader tablet {
          at = {
            min = [2, 0, 2]
            max = [3, 0, 2]
          }
          data = "tablet.txt"
        }
        """);
    write("data/tablet.txt", tablet);
    write("data/spare.txt", "no member names this file\n");

    Files.copy(SHAPES_BASE.resolve("ae.lock"), site.resolve("ae.lock"));
    Path jars = Files.createDirectories(site.resolve(".ae/components"));
    try (var files = Files.list(SHAPES_BASE.resolve(".ae/components"))) {
      for (Path jar : files.toList()) {
        Files.copy(jar, jars.resolve(jar.getFileName().toString()));
      }
    }
  }

  // The check of a receipt for the reader site, which the tests below change files under.
  private Verification checkReceipt(Landing landing, String receiptId) throws IOException {
    return verify(receiptId, landing.snapshot());
  }

  // Plans the site with `--stage 1`, so each unit is a stage of its own, applies every stage and
  // has
  // the sandbox serve the world they make. The landing names the receipt of the last stage.
  private Landing landStaged() throws IOException {
    String fetched = fetchSnapshot();
    String registry = fetchRegistry();
    var outcome =
        new Planner(site, BUILD).plan(new DigestPrefix(fetched), new DigestPrefix(registry), 1);
    String planId = ((Outcome.Done<Planned>) outcome).value().planId();
    PlanReading.Accepted plan = read(planId);
    int stages = plan.staging().orElseThrow().stages().size();

    var replies = new Reply[stages];
    for (int stage = 0; stage < stages; stage++) {
      long cells = plan.stage(stage).cells().units().stream().mapToLong(List::size).sum();
      String key = planId + ":r-" + "%012d".formatted(stage + 1);
      var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
      var state =
          new TransactionState(key, request, cells, cells, new Progress.Done(1728003L + stage));
      replies[stage] = new Reply(202, new String(state.toBytes(), StandardCharsets.UTF_8));
    }
    sandbox.on("POST /v1/transactions", replies);

    var applied = assertInstanceOf(ApplyOutcome.Staged.class, apply(planId));

    assertEquals(stages, applied.sent().size());

    var world = new WorldImage(before);
    for (byte[] body : sandbox.posted()) {
      world.execute(
          switch (TransactionRequest.read(body)) {
            case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
            case Parsed.Invalid<TransactionRequest> invalid ->
                throw new AssertionError("the posted request is invalid: " + invalid);
          });
    }
    sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728100).toBytes()));
    return new Landing(planId, applied.sent().getLast().receiptId(), world, fetchSnapshot());
  }

  @Test
  void aPlanThatListsADataFileLandsUntilThatFileChangesOrGoes() throws IOException {
    readerSite("a tablet that picks stone\n");
    Landing landing = land();
    var landed = new Verification.Landed(landing.planId(), List.of());

    assertEquals(List.of("data/tablet.txt"), read(landing.planId()).dataFiles());

    // The check reads the file the plan lists, with no component to say it is named.
    assertEquals(landed, checkReceipt(landing, landing.receiptId()));

    // An unlisted raw file is no change, whether changed or added.
    write("data/spare.txt", "changed after the apply\n");
    write("data/more.txt", "added after the apply\n");

    assertEquals(landed, checkReceipt(landing, landing.receiptId()));

    write("data/solved/floor.grade", "new result");
    assertEquals(
        List.of("AE6010 designs_changed"), reasons(checkReceipt(landing, landing.receiptId())));
    Files.delete(site.resolve("data/solved/floor.grade"));
    assertEquals(landed, checkReceipt(landing, landing.receiptId()));

    // The listed file with another byte, then with its bytes back, then gone.
    write("data/tablet.txt", "b tablet that picks dirt\n");

    assertEquals(
        List.of("AE6010 designs_changed"), reasons(checkReceipt(landing, landing.receiptId())));

    write("data/tablet.txt", "a tablet that picks stone\n");

    assertEquals(landed, checkReceipt(landing, landing.receiptId()));

    Files.delete(site.resolve("data/tablet.txt"));

    assertEquals(
        List.of("AE6010 designs_changed"), reasons(checkReceipt(landing, landing.receiptId())));
  }

  // Lays the version of the library `fixture.tablets` that ships the files beside its
  // `library.json`, locks it in place of any other, and returns its directory relative to the site.
  // The directory of another version stays where it is. No version holds a design file, so none
  // changes the designs the check hashes.
  private String lockTablets(Map<String, String> shipped) throws IOException {
    var files = new TreeMap<String, String>(shipped);
    files.put("library.json", "{\"uses\": []}\n");
    List<JsonValue> manifest =
        files.entrySet().stream()
            .<JsonValue>map(file ->
                new JsonArray(
                    List.of(
                        new JsonString(file.getKey()),
                        new JsonString(
                            Fingerprint.of(file.getValue().getBytes(StandardCharsets.UTF_8))
                                .text()))))
            .toList();
    Fingerprint version = Fingerprint.of(new JsonArray(manifest));
    String directory = ".ae/libraries/" + version.digits();
    for (var file : files.entrySet()) {
      write(directory + "/" + file.getKey(), file.getValue());
    }
    lockLibraries("\"fixture.tablets\": \"" + version.text() + "\"");
    return directory;
  }

  private void lockLibraries(String libraries) throws IOException {
    write(
        "ae.lock",
        Files.readString(SHAPES_BASE.resolve("ae.lock"))
            .replace("\"libraries\": {}", "\"libraries\": {" + libraries + "}"));
  }

  // Lands the reader site with its tablet naming `data/tablet.txt` of the locked library, and
  // returns the landing once the check of it answers that it landed.
  private Landing landLibraryTablet() throws IOException {
    readerSite("a file of the site that no member names\n");
    write(
        "reader.ae",
        Files.readString(site.resolve("reader.ae"))
            .replace("\"tablet.txt\"", "\"fixture.tablets:tablet.txt\""));
    String directory = lockTablets(Map.of("data/tablet.txt", "a tablet that picks stone\n"));
    Landing landing = land();

    assertEquals(List.of(directory + "/data/tablet.txt"), read(landing.planId()).dataFiles());
    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        checkReceipt(landing, landing.receiptId()));
    return landing;
  }

  // The check answers that the designs changed, although the file the plan lists is still on disk.
  private void assertDesignsChangedWithTheFileInPlace(Landing landing) throws IOException {
    assertTrue(Files.isRegularFile(site.resolve(read(landing.planId()).dataFiles().getFirst())));
    assertEquals(
        List.of("AE6010 designs_changed"), reasons(checkReceipt(landing, landing.receiptId())));
  }

  @Test
  void aPlanIsOutOfDateOnceItsLibraryIsLockedWithOtherBytes() throws IOException {
    Landing landing = landLibraryTablet();

    lockTablets(Map.of("data/tablet.txt", "a tablet that still picks stone\n"));

    assertDesignsChangedWithTheFileInPlace(landing);
  }

  @Test
  void aPlanIsOutOfDateOnceItsLibraryIsLockedAtAnotherDirectoryWithTheSameBytes()
      throws IOException {
    Landing landing = landLibraryTablet();

    lockTablets(
        Map.of(
            "data/tablet.txt", "a tablet that picks stone\n",
            "data/notes.txt", "added in this version\n"));

    assertDesignsChangedWithTheFileInPlace(landing);
  }

  @Test
  void aPlanIsOutOfDateOnceTheLockDropsItsLibrary() throws IOException {
    Landing landing = landLibraryTablet();

    lockLibraries("");

    assertDesignsChangedWithTheFileInPlace(landing);
  }

  @Test
  void aStagedPlanLandsAtALaterStageUntilAListedDataFileChanges() throws IOException {
    readerSite("a tablet that picks stone\n");
    Landing landing = landStaged();
    var landed = new Verification.Landed(landing.planId(), List.of());
    // The receipt is of a stage after the first, whose view of the plan keeps the data files.
    assertTrue(Integer.parseInt(landing.receiptId().substring("r-".length())) > 1);

    assertEquals(landed, checkReceipt(landing, landing.receiptId()));

    write("data/spare.txt", "changed after the apply\n");

    assertEquals(landed, checkReceipt(landing, landing.receiptId()));

    write("data/tablet.txt", "b tablet that picks dirt\n");

    assertEquals(
        List.of("AE6010 designs_changed"), reasons(checkReceipt(landing, landing.receiptId())));
  }

  @Test
  void countsLeafDistanceAndSnowyOnlyWhenTheReceiptDoesNotMaskThem() {
    var leaf = new Content.Plain("minecraft:oak_leaves", Map.of("distance", "7"));
    var nearer = new Content.Plain(leaf.block(), Map.of("distance", "1"));
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var snowy = new Content.Plain(grass.block(), Map.of("snowy", "true"));
    var unmasked = new Equality(Map.of());
    var masked =
        new Equality(
            Map.of(
                leaf.block(), new Mask(List.of("distance"), List.of(), List.of()),
                grass.block(), new Mask(List.of(), List.of(), List.of(), List.of("snowy"))));
    assertEquals(GameChange.LEAVES, Verifier.reportableChange(unmasked, nearer, leaf));
    assertEquals(GameChange.SOIL, Verifier.reportableChange(unmasked, snowy, grass));
    assertEquals(GameChange.NONE, Verifier.reportableChange(masked, nearer, leaf));
    assertEquals(GameChange.NONE, Verifier.reportableChange(masked, snowy, grass));
  }

  @Test
  void reportsAcceptedGameChangesSeparatelyEvenWhenAnotherCellDiffers() throws IOException {
    var none = new Registry.States(Map.of(), Map.of());
    var leaves =
        new Registry.States(
            Map.of(
                "distance", List.of("1", "7"),
                "persistent", List.of("true", "false"),
                "waterlogged", List.of("true", "false")),
            Map.of("distance", "7", "persistent", "true", "waterlogged", "false"));
    var registry =
        new Registry(
            "1.20.1",
            Map.of("minecraft", "1.20.1"),
            Map.of(
                "minecraft:air", family(none),
                "minecraft:dirt", family(none),
                "minecraft:oak_leaves", family(leaves),
                "minecraft:stone", family(none)));
    sandbox.on("GET /v1/registry", answer(registry.toBytes()));
    write("floor.ae", FLOOR_ELEMENT.replace("minecraft:stone", "minecraft:oak_leaves"));
    write("post.ae", POST_ELEMENT.replace("minecraft:stone", "minecraft:dirt"));
    var landing = land();
    var world = landing.world();
    world.set(
        FLOOR,
        new Content.Plain(
            "minecraft:oak_leaves",
            Map.of("distance", "1", "persistent", "true", "waterlogged", "false")));
    world.set(POST, new Content.Plain("minecraft:grass_block", Map.of("snowy", "false")));
    var copy = storeCopy(world.snapshot(1728100));
    var landed = assertInstanceOf(Verification.Landed.class, verify(landing.receiptId(), copy));
    assertEquals(new Verification.GameChanges(1, 1), landed.gameChanges());

    world.set(
        new Position(0, 0, 0),
        new Content.Plain(
            "minecraft:oak_leaves",
            Map.of("distance", "1", "persistent", "false", "waterlogged", "false")));
    var changed = storeCopy(world.snapshot(1728100));
    var differs = differences(landing, 1, verify(landing.receiptId(), changed));
    assertEquals(landed.gameChanges(), differs.gameChanges());
    assertEquals(
        "false", differs.groups().getFirst().difference().found().properties().get("persistent"));
  }

  @Test
  void capsGroupsAndCellsIndependentlyAfterCountingEveryOccurrence() throws IOException {
    write("floor.ae", FLOOR_ELEMENT.replace("[1, 0, 0]", "[15, 0, 15]"));
    Files.delete(site.resolve("post.ae"));
    var landing = land();
    var world = landing.world();
    for (int x = 0; x < 16; x++) {
      for (int z = 0; z < 16; z++) {
        world.set(new Position(x, 0, z), AIR);
      }
    }
    for (int z = 0; z < 17; z++) {
      world.set(
          new Position(z / 16, 0, z % 16),
          new Content.Plain("minecraft:stone", Map.of("variant", "v" + z)));
    }
    var copy = storeCopy(world.snapshot(1728100));
    var differs = differences(landing, 256, verify(landing.receiptId(), copy));
    assertEquals(16, differs.groups().size());
    assertEquals(2, differs.groupsOmitted());
    assertEquals(16, differs.cells().size());
    assertEquals(240, differs.cellsOmitted());
    var largest = differs.groups().getFirst();
    assertEquals(239, largest.count());
    assertEquals("minecraft:air", largest.difference().found().block());
    assertEquals(1, largest.first().x());
    assertEquals(1, largest.first().z());
    assertEquals(0, differs.groups().get(1).first().x());
    assertEquals(0, differs.groups().get(1).first().z());
    assertEquals(14, differs.groups().getLast().first().z());
    assertEquals(2, differs.cells().getLast().at().x());
    assertEquals(0, differs.cells().getLast().at().z());
    assertEquals(differs, verify(landing.receiptId(), copy));
  }

  @Test
  void aCopyOfTheFetchedSnapshotWithOneCellChangedBackIsADifference() throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, AIR);
    String copy = storeCopy(landing.world().snapshot(1728100));

    Verification verdict = verify(landing.receiptId(), copy);

    // The verdict names the applied plan.
    differences(landing, 1, verdict);
  }

  @Test
  void aCopyOfTheFetchedSnapshotWithACellChangedToAThirdContentIsADifference() throws IOException {
    Landing landing = land();
    // The cell holds neither what the plan wrote nor what it expected.
    landing.world().set(POST, DIRT);
    String copy = storeCopy(landing.world().snapshot(1728100));

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void aCopyOfTheFetchedSnapshotWithOnlyABlockStatePropertyChangedIsADifference()
      throws IOException {
    Landing landing = land();
    landing.world().set(FLOOR, WET_STONE);
    String copy = storeCopy(landing.world().snapshot(1728100));

    Verification verdict = verify(landing.receiptId(), copy);

    // The same block with other properties is other content.
    differences(landing, 1, verdict);
  }

  @Test
  void aSnapshotFetchedBeforeTheApplyIsADifferenceInEveryCell() throws IOException {
    Landing landing = land();
    String stale = storeCopy(before);

    Verification verdict = verify(landing.receiptId(), stale);

    // A difference outranks a snapshot read before the apply finished.
    var differs = differences(landing, 3, verdict);
    var group = differs.groups().getFirst();
    assertEquals(3, group.count());
    assertEquals("minecraft:stone", group.difference().expected().block());
    assertEquals("minecraft:air", group.difference().found().block());
    assertEquals(0, group.first().x());
    assertEquals(0, group.first().y());
    assertEquals(0, group.first().z());
  }

  @Test
  void aDifferenceIsReportedEvenWhenAnotherCellOfThePlanWasNotRead() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();
    // The snapshot starts a layer above the floor, so the two floor cells and the post are not
    // read, and the shelf holds air.
    String copy = storeCopy(filled("minecraft:overworld", 1, AIR, 1728100));

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void aDifferenceOutranksDesignsThatChangedSinceTheApply() throws IOException {
    Landing landing = land();
    write("floor.ae", FLOOR_ELEMENT.replace("[1, 0, 0]", "[3, 0, 0]"));
    landing.world().set(POST, AIR);
    String copy = storeCopy(landing.world().snapshot(1728100));

    Verification verdict = verify(landing.receiptId(), copy);

    differences(landing, 1, verdict);
  }

  @Test
  void designsThatGrewSinceTheApplyAreNotChecked() throws IOException {
    Landing landing = land();
    // Every cell the applied plan wrote holds its content, but the floor now runs two cells
    // further, so the designs need not plan to those cells.
    write("floor.ae", FLOOR_ELEMENT.replace("[1, 0, 0]", "[3, 0, 0]"));
    Map<String, String> files = siteFiles();

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    assertEquals(List.of("AE6010 designs_changed"), reasons(verdict));
    assertEquals(files, siteFiles());
  }

  @Test
  void aNewDesignSinceTheApplyIsNotChecked() throws IOException {
    Landing landing = land();
    write("lamp.ae", POST_ELEMENT.replace("post", "lamp").replace("5", "9"));

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    // The files the site reads are not those the plan was made from.
    assertEquals(List.of("AE6010 designs_changed"), reasons(verdict));
  }

  @Test
  void aDesignWithASyntaxErrorHasNoModelHashAndIsNotChecked() throws IOException {
    Landing landing = land();
    write("floor.ae", FLOOR_ELEMENT.substring(0, FLOOR_ELEMENT.lastIndexOf('}')));

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    // A file with no canonical form gives the check no syntax finding of its own.
    assertEquals(List.of("AE6010 designs_changed"), reasons(verdict));
  }

  @Test
  void aNewDesignWithASyntaxErrorBesideTheAppliedDesignsIsNotChecked() throws IOException {
    Landing landing = land();
    // Every file the applied plan was made from is as it was, so the files that have a canonical
    // form still hash to the applied plan's model.
    String lamp = POST_ELEMENT.replace("post", "lamp");
    write("lamp.ae", lamp.substring(0, lamp.lastIndexOf('}')));

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    // A file the site reads with no canonical form counts as changed designs on its
    // own.
    assertEquals(List.of("AE6010 designs_changed"), reasons(verdict));
  }

  @Test
  void aChangeToTheLayoutOfADesignAloneIsNotAChange() throws IOException {
    Landing landing = land();
    write("floor.ae", FLOOR_ELEMENT.replace("  block = ", "\n      block   =   "));

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    // The model hash takes each file in canonical form.
    assertEquals(new Verification.Landed(landing.planId(), List.of()), verdict);
  }

  @Test
  void anAppliedPlanThatIsGoneIsNotCheckedAndNotPublishedAgain() throws IOException {
    Landing landing = land();
    deleteTree(site.resolve(".ae/plans/" + landing.planId()));
    Map<String, String> files = siteFiles();

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    assertEquals(List.of("AE5006 unknown"), reasons(verdict));
    assertEquals(landing.planId(), ((Finding.Named) onlyFinding(verdict)).name());
    assertEquals(files, siteFiles());
  }

  @Test
  void anAppliedPlanTheReaderRefusesIsNotCheckedWhateverTheWorldHolds() throws IOException {
    Landing landing = land();
    String manifest = ".ae/plans/" + landing.planId() + "/manifest.json";
    write(manifest, "{}");
    String stale = storeCopy(before);

    Verification verdict = verify(landing.receiptId(), stale);

    // Without the plan's cells there is nothing to compare, and the directory is left
    // as it is.
    assertEquals(List.of("AE5006 invalid_members"), reasons(verdict));
    assertEquals(landing.planId(), ((Finding.Named) onlyFinding(verdict)).name());
    assertEquals("{}", Files.readString(site.resolve(manifest), StandardCharsets.UTF_8));
  }

  @Test
  void aSnapshotReadBeforeTheApplyFinishedIsNotLanded() throws IOException {
    Landing landing = land();
    // Every cell holds what the plan wrote, but the snapshot predates the tick the apply ended in.
    String early = storeCopy(landing.world().snapshot(1728002));

    Verification verdict = verify(landing.receiptId(), early);

    assertEquals(List.of("AE6010 early_snapshot"), reasons(verdict));
  }

  @Test
  void aSnapshotReadInTheTickTheApplyFinishedInIsLanded() throws IOException {
    Landing landing = land();
    String sameTick = storeCopy(landing.world().snapshot(1728003));

    Verification verdict = verify(landing.receiptId(), sameTick);

    assertEquals(new Verification.Landed(landing.planId(), List.of()), verdict);
  }

  // A tile of air at the chunk (5, 5), which holds no cell of the plan.
  private static Snapshot farTile(long tick) {
    var run = new SnapshotChunk.Run(0, 256 * 16);
    var chunk = new SnapshotChunk.Ok(new ChunkPos(5, 5), List.of(AIR), List.of(run));
    return new Snapshot(
        "minecraft:overworld", tick, 0, 16, new Snapshot.Area(5, 5, 1, 1), List.of(chunk));
  }

  @Test
  void aTiledSnapshotWithATileReadBeforeTheApplyFinishedIsNotLanded() throws IOException {
    Landing landing = land();
    // The tile of the plan's cells was read after the apply ended, but another tile before it, so
    // the manifest's tick, the least of its tiles', is early.
    String tiled =
        TestManifests.store(site, List.of(landing.world().snapshot(1728200), farTile(1728002)));

    Verification verdict = verify(landing.receiptId(), tiled);

    assertEquals(List.of("AE6010 early_snapshot"), reasons(verdict));
  }

  @Test
  void aTiledSnapshotWhoseTilesWereAllReadAfterTheApplyFinishedIsLanded() throws IOException {
    Landing landing = land();
    String tiled =
        TestManifests.store(site, List.of(landing.world().snapshot(1728003), farTile(1728200)));

    Verification verdict = verify(landing.receiptId(), tiled);

    assertEquals(new Verification.Landed(landing.planId(), List.of()), verdict);
  }

  @Test
  void anIndexDiffOfATiledSnapshotThatHoldsNoAppliedCellIsPlacedAtTheManifest() throws IOException {
    land();
    String tiled = TestManifests.store(site, List.of(farTile(1728200)));

    DiffOutcome diff = new DriftJudge(site).diff(new DigestPrefix(tiled.substring(0, 7)));

    Finding finding = assertInstanceOf(DiffOutcome.NotChecked.class, diff).finding();
    assertEquals("AE5005 unread_records", finding.code().text() + " " + finding.cause().text());
    assertEquals(tiled.substring(0, 7), ((Finding.Named) finding).name());
    assertEquals(
        new org.assemblyengine.engine.core.Place.WholeFile(".ae/manifests/" + tiled + ".json"),
        finding.place());
  }

  @Test
  void aBuildOverTerrainDugOutAfterThePlanFailsThePhysicalRule() throws IOException {
    // The shelf stands on a beam the snapshot the plan was made from holds, so the plan raises no
    // finding, and the beam is dug out before the snapshot of the check.
    write("shelf.ae", SHELF_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        verify(landing.receiptId(), landing.snapshot()));

    landing.world().set(BEAM, AIR);
    String dug = storeCopy(landing.world().snapshot(1728200));

    Verification verdict = verify(landing.receiptId(), dug);

    assertEquals(new Verification.Floating(landing.planId(), 1), verdict);
  }

  @Test
  void aPlanThatRewritesAnIslandThatFloatedBeforeItLandsOnTheWorldBeforeAtEachFrom()
      throws IOException {
    // The shelf's cell holds dirt in the air in the snapshot the plan was made from, so that dirt
    // floated before the plan, and the plan sets stone there. The stone floats in the snapshot of
    // the check as the dirt did, which is no new finding: the world
    // before holds the plan's `from` in the write cell, and not air.
    write("shelf.ae", SHELF_ELEMENT);
    var island = new WorldImage(before);
    island.set(SHELF, DIRT);
    before = island.snapshot(1728000);
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    assertEquals(new Verification.Landed(landing.planId(), List.of()), verdict);
  }

  @Test
  void aFloatingComponentIsNotCheckedWhenTheSnapshotWasReadBeforeTheApplyFinished()
      throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();
    landing.world().set(BEAM, AIR);
    // The beam is dug out, so the shelf floats, but the snapshot predates the end of the apply.
    String early = storeCopy(landing.world().snapshot(1728002));

    Verification verdict = verify(landing.receiptId(), early);

    // The world was not checked, so it has no physical finding.
    assertEquals(List.of("AE6010 early_snapshot"), reasons(verdict));
  }

  @Test
  void aFloatingComponentIsNotCheckedWhenTheDesignsChangedSinceTheApply() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();
    landing.world().set(BEAM, AIR);
    String dug = storeCopy(landing.world().snapshot(1728200));
    write("lamp.ae", POST_ELEMENT.replace("post", "lamp").replace("5", "9"));

    Verification verdict = verify(landing.receiptId(), dug);

    // A world that was not checked has no physical finding.
    assertEquals(List.of("AE6010 designs_changed"), reasons(verdict));
  }

  @Test
  void aCellThatDiffersOutranksThePhysicalRule() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();
    landing.world().set(BEAM, AIR);
    landing.world().set(SHELF, AIR);
    String dug = storeCopy(landing.world().snapshot(1728200));

    // The shelf cell differs, so the verdict is the cell's.
    differences(landing, 1, verify(landing.receiptId(), dug));
  }

  // The snapshot of the sandbox with a beam of dirt at `BEAM`, which the shelf stands on.
  private Snapshot withBeam() {
    var world = new WorldImage(before);
    world.set(BEAM, DIRT);
    return world.snapshot(1728000);
  }

  private static List<String> codes(Planned planned) {
    return planned.findings().stream().map(finding -> finding.code().text()).toList();
  }

  // Each finding of a floating component as its code and the cells it lists, as `x y z`.
  private static List<String> floating(Planned planned) {
    return planned.findings().stream()
        .filter(finding ->
            finding.code() == Code.PHYSICAL_COMPONENT
                || finding.code() == Code.PHYSICAL_FLOATING_BUILD)
        .map(finding ->
            finding.code().text()
                + " "
                + finding.cells().listed().stream()
                    .map(at -> at.x() + " " + at.y() + " " + at.z())
                    .toList())
        .toList();
  }

  // Plans the site against a stored copy of the world.
  private Planned planOf(Snapshot world) throws IOException {
    String stored = storeCopy(world);
    String registry = fetchRegistry();
    var outcome =
        new Planner(site, BUILD).plan(new DigestPrefix(stored), new DigestPrefix(registry));
    return ((Outcome.Done<Planned>) outcome).value();
  }

  // A `cells` element of one box of a block of `minecraft`.
  private static String cellsElement(String name, String min, String max, String block) {
    return """
    cells %s {
      box = {
        min = [%s]
        max = [%s]
      }
      block = "minecraft:%s"
    }
    """
        .formatted(name, min, max, block);
  }

  // Applies a stem of two blocks with a cap on it, and then has the design take the stem away, so
  // that a plan made now cuts the cap loose without writing it.
  private Landing landStemAndCap() throws IOException {
    write("stem.ae", cellsElement("stem", "8, 0, 8", "8, 1, 8", "stone"));
    write("cap.ae", cellsElement("cap", "8, 2, 8", "8, 2, 8", "stone"));
    Landing landing = land();
    write("stem.ae", cellsElement("stem", "8, 0, 8", "8, 1, 8", "air"));
    return landing;
  }

  // The air world with a column of somebody's dirt four blocks high.
  private Snapshot somebodysColumn() {
    var world = new WorldImage(filled("minecraft:overworld", 0, AIR, 1728000));
    for (int y = 0; y < 4; y++) {
      world.set(new Position(8, y, 8), DIRT);
    }
    return world.snapshot(1728000);
  }

  // Serves a world in which somebody has stacked two blocks of dirt, on the beam's cell and the
  // shelf's.
  private void somebodysStack() {
    var world = new WorldImage(before);
    world.set(BEAM, DIRT);
    world.set(SHELF, DIRT);
    before = world.snapshot(1728000);
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
  }

  // The dirt under the upper block of the stack is set to air.
  private static final String TRENCH_ELEMENT =
      """
      cells trench {
        box = {
          min = [8, 0, 8]
          max = [8, 0, 8]
        }
        block = "minecraft:air"
      }
      """;

  private static final String LEDGE_ELEMENT =
      """
      cells ledge {
        box = {
          min = [4, 5, 4]
          max = [5, 5, 4]
        }
        block = "minecraft:stone"
      }
      """;

  @Test
  void aFloatingBoxAndAFloatingComponentElementPlanApplyCheckAndRollBack() throws IOException {
    readerSite("a");
    write(
        "reader.ae",
        """
        reader tablet {
          at = {
            min = [2, 5, 2]
            max = [3, 5, 2]
          }
          data = "tablet.txt"
        }
        """);
    write("ledge.ae", LEDGE_ELEMENT);

    Planned planned = plan();
    assertEquals(List.of("AE4091", "AE4091"), codes(planned));
    assertFalse(read(planned.planId()).blocking());

    Landing landing = land(planned, "r-000000000001", new WorldImage(before));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        verify(landing.receiptId(), landing.snapshot()));

    rollBack(landing, "r-000000000002");

    assertEquals(new WorldImage(before).snapshot(0), landing.world().snapshot(0));
  }

  @Test
  void aCutUnderSomebodysBlockBlocksUntilADowngradeSaysItIsMeantToHang() throws IOException {
    somebodysStack();
    write("trench.ae", TRENCH_ELEMENT);

    Planned blocked = plan();
    assertEquals(List.of("AE4090"), codes(blocked));
    assertTrue(read(blocked.planId()).blocking());

    write(
        "trench.ae",
        TRENCH_ELEMENT
            + """

            downgrade trench {
              code = "AE4090"
              reason = "The block is meant to hang over the trench."
            }
            """);

    Planned allowed = plan();
    assertEquals(List.of("AE4090"), codes(allowed));
    assertFalse(read(allowed.planId()).blocking());

    Landing landing = land(allowed, "r-000000000001", new WorldImage(before));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        verify(landing.receiptId(), landing.snapshot()));

    rollBack(landing, "r-000000000002");

    assertEquals(new WorldImage(before).snapshot(0), landing.world().snapshot(0));
  }

  // A `cells` element of the dirt that somebodysStack leaves on the shelf's cell, with the member.
  private static String keptElement(String member) {
    return """
    cells kept {
      box = {
        min = [8, 1, 8]
        max = [8, 1, 8]
      }
      block = "minecraft:dirt"
    %s}
    """
        .formatted(member);
  }

  @Test
  void aBlockTheDesignAdoptsIsItsOwnToCutLooseAndOneItOnlyMatchesIsNot() throws IOException {
    somebodysStack();
    write("trench.ae", TRENCH_ELEMENT);

    write("kept.ae", keptElement("  adopt = in_place\n"));
    assertEquals(List.of("AE4091"), codes(plan()));

    // In place but not adopted, the block is written by nothing and recorded by nothing.
    write("kept.ae", keptElement(""));
    assertEquals(List.of("AE5007", "AE4090"), codes(plan()));
  }

  @Test
  void anIslandThatFloatedBeforeRaisesNothingAndBuildingOnToItCutsNobody() throws IOException {
    var world = new WorldImage(before);
    world.set(new Position(8, 5, 8), DIRT);
    before = world.snapshot(1728000);
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    assertEquals(List.of(), codes(plan()));

    write(
        "ledge.ae", LEDGE_ELEMENT.replace("[4, 5, 4]", "[9, 5, 8]").replace("5, 5, 4", "9, 5, 8"));

    assertEquals(List.of("AE4091"), codes(plan()));
  }

  @Test
  void cuttingLooseAnEarlierBuildOfItsOwnIsNoFaultOfThePlanOrTheCheck() throws IOException {
    String stem =
        """
        cells stem {
          box = {
            min = [15, 0, 8]
            max = [15, 1, 8]
          }
          block = "minecraft:stone"
        }
        """;
    write("stem.ae", stem);
    write(
        "cap.ae",
        """
        cells cap {
          box = {
            min = [15, 2, 8]
            max = [16, 2, 8]
          }
          block = "minecraft:stone"
        }
        """);
    write("site.ae", SITE.replace("[15, 15, 15]", "[31, 15, 15]"));
    before = twoChunks();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing first = land();

    // The cap is not written again: the index alone says it is the design's, and its far cell is
    // in a chunk the plan writes nothing in. The floor, the post and the cap are in place already,
    // so each sets no cell.
    write("stem.ae", stem.replace("minecraft:stone", "minecraft:air"));
    Planned planned = plan();
    assertEquals(List.of("AE5007", "AE5007", "AE5007", "AE4091"), codes(planned));
    assertFalse(read(planned.planId()).blocking());

    Landing second = land(planned, "r-000000000002", first.world());

    assertEquals(
        new Verification.Landed(second.planId(), List.of()),
        verify(second.receiptId(), second.snapshot()));
  }

  @Test
  void aGroundedBuildDugOutBesideAFloatingOneStillDiffersByOne() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    write("ledge.ae", LEDGE_ELEMENT);
    before = withBeam();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    Landing landing = land();
    landing.world().set(BEAM, AIR);
    String dug = storeCopy(landing.world().snapshot(1728200));

    // The ledge floats as the plan showed it; the shelf does not.
    assertEquals(new Verification.Floating(landing.planId(), 1), verify(landing.receiptId(), dug));

    // A block put beside the shelf afterwards joins what floats and takes the fault from nothing.
    landing.world().set(new Position(9, 1, 8), DIRT);
    String joined = storeCopy(landing.world().snapshot(1728300));

    assertEquals(
        new Verification.Floating(landing.planId(), 1), verify(landing.receiptId(), joined));
  }

  @Test
  void aBlockPutAgainstAFloatingBuildIsNoFaultOfTheBuild() throws IOException {
    write("ledge.ae", LEDGE_ELEMENT);
    Landing landing = land();
    landing.world().set(new Position(6, 5, 4), DIRT);
    String joined = storeCopy(landing.world().snapshot(1728200));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()), verify(landing.receiptId(), joined));
  }

  @Test
  void aBlockPutAgainstAFloatingBuildByTheEdgeOfTheSnapshotIsNoFaultOfTheBuild()
      throws IOException {
    write("ledge.ae", LEDGE_ELEMENT.replace("[4, 5, 4]", "[13, 5, 4]").replace("5, 5,", "14, 5,"));
    Landing landing = land();
    // The dirt touches the chunk the snapshot does not hold, within the margin of the build.
    landing.world().set(new Position(15, 5, 4), DIRT);
    String joined = storeCopy(landing.world().snapshot(1728200));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()), verify(landing.receiptId(), joined));
  }

  @Test
  void aFloatingBuildIsCheckedWithoutTheSnapshotItWasPlannedFrom() throws IOException {
    write("ledge.ae", LEDGE_ELEMENT);
    Landing landing = land();
    String planned = new Fingerprint(read(landing.planId()).origin().snapshot()).digits();
    Files.delete(site.resolve(StoredKind.SNAPSHOT.path(planned)));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        verify(landing.receiptId(), landing.snapshot()));
  }

  @Test
  void aBuildPlannedToFloatAfterAPlanThatStoodIsCheckedByItsOwnPlan() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    Planned stands = planOf(withBeam());
    Planned floats = plan();

    assertNotEquals(stands.planId(), floats.planId());

    Landing landing = land(floats, "r-000000000001", new WorldImage(before));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        verify(landing.receiptId(), landing.snapshot()));
  }

  @Test
  void aBuildPlannedToStandAfterAPlanThatFloatedIsStillHeldToStanding() throws IOException {
    write("shelf.ae", SHELF_ELEMENT);
    plan();
    before = withBeam();
    Landing landing = land(planOf(before), "r-000000000001", new WorldImage(before));
    landing.world().set(BEAM, AIR);
    String dug = storeCopy(landing.world().snapshot(1728200));

    assertEquals(new Verification.Floating(landing.planId(), 1), verify(landing.receiptId(), dug));
  }

  @Test
  void aBuildAWiderSnapshotShowsFloatingIsCheckedByThePlanMadeFromIt() throws IOException {
    write("site.ae", SITE.replace("[15, 15, 15]", "[31, 15, 15]"));
    write("shelf.ae", SHELF_ELEMENT);
    // Somebody's dirt runs from the shelf up and away to the edge of the first chunk.
    var world = new WorldImage(before);
    for (int y = 2; y < 15; y++) {
      world.set(new Position(8, y, 8), DIRT);
    }
    for (int x = 9; x < 16; x++) {
      world.set(new Position(x, 14, 8), DIRT);
    }
    Snapshot narrow = world.snapshot(1728000);
    var run = new SnapshotChunk.Run(0, 256 * 16);
    var far = new SnapshotChunk.Ok(new ChunkPos(1, 0), List.of(AIR), List.of(run));
    before =
        new Snapshot(
            "minecraft:overworld",
            1728000,
            0,
            16,
            new Snapshot.Area(0, 0, 2, 1),
            List.of(narrow.chunks().getFirst(), far));

    Planned stands = planOf(narrow);
    Planned floats = planOf(before);

    assertEquals(List.of(), floating(stands));
    assertEquals(1, floating(floats).size());
    assertNotEquals(stands.planId(), floats.planId());

    Landing landing = land(floats, "r-000000000001", new WorldImage(before));

    assertEquals(
        new Verification.Landed(landing.planId(), List.of()),
        verify(landing.receiptId(), landing.snapshot()));
  }

  @Test
  void aBlockSomebodyPutWhereTheDesignBuiltIsNotItsOwn() throws IOException {
    Landing first = landStemAndCap();
    first.world().set(new Position(8, 2, 8), DIRT);
    write("cap.ae", cellsElement("cap", "2, 0, 9", "2, 0, 9", "stone"));

    Planned planned = planOf(first.world().snapshot(1728200));

    assertEquals(List.of("AE4090 [8 2 8]"), floating(planned));
    assertTrue(read(planned.planId()).blocking());
  }

  @Test
  void aFloatingBuildOfTheDesignsOwnThatCarriesSomebodysBlockListsThatBlockAlone()
      throws IOException {
    Landing first = landStemAndCap();
    Planned own = planOf(first.world().snapshot(1728200));
    first.world().set(new Position(8, 3, 8), DIRT);

    Planned joined = planOf(first.world().snapshot(1728300));

    assertEquals(List.of("AE4091 [8 2 8]"), floating(own));
    assertEquals(List.of("AE4090 [8 3 8]"), floating(joined));
  }

  @Test
  void aCellTheDesignOnceClearedIsNotItsOwnOnceSomebodyBuildsThere() throws IOException {
    before = somebodysColumn();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    write("clearing.ae", cellsElement("clearing", "8, 2, 8", "8, 3, 8", "air"));
    Landing first = land();
    first.world().set(new Position(8, 2, 8), DIRT);
    first.world().set(new Position(8, 3, 8), DIRT);
    write("clearing.ae", cellsElement("clearing", "8, 1, 8", "8, 1, 8", "air"));

    Planned planned = planOf(first.world().snapshot(1728200));

    assertEquals(List.of("AE4090 [8 2 8, 8 3 8]"), floating(planned));
  }

  @Test
  void aBuildAppliedInTheSandboxDoesNotMakeTheLiveWorldsBlocksTheDesigns() throws IOException {
    write("clearing.ae", cellsElement("clearing", "8, 2, 8", "8, 3, 8", "stone"));
    land();
    write("clearing.ae", cellsElement("clearing", "8, 1, 8", "8, 1, 8", "air"));

    // The live world never got the apply, and somebody's blocks stand on those cells.
    Planned planned = planOf(somebodysColumn());

    assertEquals(List.of("AE4090 [8 2 8, 8 3 8]"), floating(planned));
  }

  @Test
  void noRecordedCellIsTheDesignsWhileAReceiptIsNotMergedIntoTheIndex() throws IOException {
    Landing first = landStemAndCap();
    // A later apply wrote a cell elsewhere and a stop came before its merge.
    IndexSites.done(site, first.planId(), gravelOver(first, FLOOR));

    Planned planned = planOf(first.world().snapshot(1728200));

    assertEquals(List.of("AE4090 [8 2 8]"), floating(planned));
  }

  @Test
  void aBlockARollbackPutBackIsNotTheDesignsBeforeTheIndexShowsTheRollback() throws IOException {
    before = somebodysColumn();
    sandbox.on("GET /v1/snapshot", answer(before.toBytes()));
    write("plug.ae", cellsElement("plug", "8, 2, 8", "8, 2, 8", "stone"));
    land();
    var receipts = (Outcome.Done<List<StoredReceipt>>) new ReceiptStore(site).checked();
    rolledBackNotUnmerged(receipts.value().getFirst());
    write("plug.ae", cellsElement("plug", "8, 1, 8", "8, 1, 8", "air"));

    Planned planned = planOf(before);

    assertEquals(List.of("AE4090 [8 2 8, 8 3 8]"), floating(planned));
  }

  @Test
  void aCellALaterScopedClaimRetainsIsNotTheDesignsByTheReceiptItRetains() throws IOException {
    Landing first = landStemAndCap();
    wroteOver(first, true, new Position(8, 2, 8));

    Planned planned = planOf(first.world().snapshot(1728200));

    assertEquals(List.of("AE4090 [8 2 8]"), floating(planned));
  }

  @Test
  void anAdoptedBlockIsTheDesignsOnlyWhileTheAppliedPlanSaysWhatItWas() throws IOException {
    somebodysStack();
    write("kept.ae", keptElement("  adopt = in_place\n"));
    Landing first = land();
    // Nothing adopts the block now, so only the record of the apply can say it is the design's.
    write("kept.ae", keptElement(""));
    write("trench.ae", TRENCH_ELEMENT);
    Snapshot world = first.world().snapshot(1728200);

    assertEquals(List.of("AE4091 [8 1 8]"), floating(planOf(world)));

    deleteTree(site.resolve(".ae/plans/" + first.planId()));

    assertEquals(List.of("AE4090 [8 1 8]"), floating(planOf(world)));
  }

  @Test
  void everyBuildOfItsOwnThatAPlanCutsLooseWarnsOnceBesideWhatItBuildsInTheAir()
      throws IOException {
    write("mast.ae", cellsElement("mast", "3, 0, 3", "3, 1, 3", "stone"));
    write("sign.ae", cellsElement("sign", "3, 2, 3", "3, 2, 3", "stone"));
    Landing first = landStemAndCap();
    write("mast.ae", cellsElement("mast", "3, 0, 3", "3, 1, 3", "air"));
    write("ledge.ae", LEDGE_ELEMENT);

    Planned planned = planOf(first.world().snapshot(1728200));

    assertEquals(
        List.of("AE4091 [4 5 4, 5 5 4]", "AE4091 [3 2 3]", "AE4091 [8 2 8]"), floating(planned));
    assertFalse(read(planned.planId()).blocking());
  }

  @Test
  void aSnapshotOfAnotherDimensionReadsNoCellAndShowsNoDifference() throws IOException {
    Landing landing = land();
    // Air in every cell, which is not what the plan wrote, but in the nether.
    String nether = storeCopy(filled("minecraft:the_nether", 0, AIR, 1728100));

    Verification verdict = verify(landing.receiptId(), nether);

    // The causes come in the order the check lists them.
    assertEquals(List.of("AE6010 unread_cells", "AE6010 other_dimension"), reasons(verdict));
  }

  @Test
  void aSnapshotThatDoesNotReadTheChunkIsNotCheckedAndNotPassed() throws IOException {
    Landing landing = land();
    var unsafe =
        new Snapshot(
            "minecraft:overworld",
            1728100,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(new SnapshotChunk.Missing(new ChunkPos(0, 0), ChunkStatus.UNSAFE)));
    String copy = storeCopy(unsafe);

    Verification verdict = verify(landing.receiptId(), copy);

    assertEquals(List.of("AE6010 unread_cells"), reasons(verdict));
  }

  @Test
  void everyCauseOfNotCheckedIsGivenInOrder() throws IOException {
    Landing landing = land();
    write("lamp.ae", POST_ELEMENT.replace("post", "lamp").replace("5", "9"));
    String early = storeCopy(filled("minecraft:the_nether", 0, AIR, 1728002));

    Verification verdict = verify(landing.receiptId(), early);

    assertEquals(
        List.of(
            "AE6010 designs_changed",
            "AE6010 unread_cells",
            "AE6010 early_snapshot",
            "AE6010 other_dimension"),
        reasons(verdict));
  }

  @Test
  void aSnapshotThatIsNotStoredIsNotChecked() throws IOException {
    Landing landing = land();

    Verification verdict = verify(landing.receiptId(), "0".repeat(64));

    // The finding ae plan raises for the prefix.
    assertEquals(
        new Finding.Named(
            Code.STORED_FILE,
            Cause.UNKNOWN,
            org.assemblyengine.engine.core.Place.NONE,
            "0".repeat(64)),
        onlyFinding(verdict));
  }

  @Test
  void aSnapshotIsReadBeforeTheAppliedPlan() throws IOException {
    Landing landing = land();
    deleteTree(site.resolve(".ae/plans/" + landing.planId()));

    Verification verdict = verify(landing.receiptId(), "0".repeat(64));

    // A snapshot that cannot be found is reported before a plan that cannot be read.
    assertEquals(List.of("AE8003 unknown"), reasons(verdict));
  }

  @Test
  void aReceiptThatRollsBackIsNotCheckedAsAnAppliedBuild() throws IOException {
    Landing landing = land();
    failedRollback(landing);

    Verification verdict = verify("r-000000000002", landing.snapshot());

    // The finding names the receipt and is placed at its directory.
    assertEquals(
        new Finding.Named(
            Code.CHECK_BUILD,
            Cause.NOT_APPLY,
            new org.assemblyengine.engine.core.Place.WholeFile("receipts/r-000000000002"),
            "r-000000000002"),
        onlyFinding(verdict));
  }

  @Test
  void aReceiptStoreTheReaderRefusesIsNotChecked() throws IOException {
    Landing landing = land();
    Files.createDirectories(site.resolve("receipts/stray"));

    Verification verdict = verify(landing.receiptId(), landing.snapshot());

    Finding finding = onlyFinding(verdict);

    assertEquals("AE6008 wrong_files", finding.code().text() + " " + finding.cause().text());
    assertEquals(
        "receipts/stray is not a receipt directory",
        assertInstanceOf(Finding.Named.class, finding).name());
  }

  @Test
  void aReceiptTheStoreDoesNotHoldIsNotChecked() throws IOException {
    Landing landing = land();

    Verification verdict = verify("r-000000000009", landing.snapshot());

    var finding = assertInstanceOf(Finding.Named.class, onlyFinding(verdict));

    assertEquals(Cause.UNKNOWN, finding.cause());
    assertEquals("r-000000000009", finding.name());
    assertEquals(
        new org.assemblyengine.engine.core.Place.WholeFile("receipts/r-000000000009"),
        finding.place());
  }

  @Test
  void aReceiptThatIsNotDoneIsNotChecked() throws IOException {
    String fetched = fetchSnapshot();
    String registry = fetchRegistry();
    var outcome =
        new Planner(site, BUILD).plan(new DigestPrefix(fetched), new DigestPrefix(registry));
    String planId = ((Outcome.Done<Planned>) outcome).value().planId();

    var failure =
        new Failure(
            FailureCode.EXPECTATION_FAILED,
            "A cell does not hold the content the transaction expects.",
            List.of(new Place.AtCell(new Position(0, 0, 0))),
            0);
    sandbox.on(
        "POST /v1/transactions",
        transaction(planId, 3, new Progress.Failed(failure, 1728001, List.of())));

    assertInstanceOf(ApplyOutcome.Refused.class, apply(planId));

    Verification verdict = verify("r-000000000001", fetched);

    assertEquals(List.of("AE6010 not_done"), reasons(verdict));
  }
}
