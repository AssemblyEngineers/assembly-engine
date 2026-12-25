package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.ownership.RecordedContent;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises drift's ownership history against fingerprinted requests, staged plans and unmerge.
class DriftHistoryTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String DIMENSION = "minecraft:overworld";
  private static final String RELEASE = "p-16e763482cd5b72f";
  private static final String STAGED = "p-c79d1590569d8fcd";
  private static final String STAGED_ADOPTION = "p-8711238223385171";
  private static final Position FOOTING = new Position(1, -1, 1);
  private static final String FOOTING_CHUNKS = "\"confirm_chunks\":[[0,0]],";
  private static final String DIRT_PLAN = "p-0000000000000001";
  private static final String STONE_PLAN = "p-0000000000000002";
  private static final String LOG_PLAN = "p-0000000000000003";
  private static final String ADOPTION = "p-80670d702ac684ec";
  private static final String LOG_SNAPSHOT =
      "77944e8800f137140b8051d365413d03c8e69e0030a6727679b0ee8bf9c16429";
  private static final String ADOPTED_SNAPSHOT =
      "7545cfb2fe88b1601cf50c0fce6d335ae76914299956ba0bd0873e8cd2342910";
  private static final ReceiptStore.Review NO_REVIEW = new ReceiptStore.Review(Optional.empty());
  private static final List<String> CO_OWNERS = List.of("gone", "stay", "tuft");

  @TempDir Path site;

  @Test
  void aStageAndAReleaseCarryTheLatestWriteUntilTheReleaseIsUndone() throws IOException {
    copyPlan("staged-released", STAGED);
    PlanReading.Accepted whole = readPlan(STAGED);
    // The later stage writes at this position. The first stage only releases its co-owner.
    Position at = whole.stage(1).cells().units().getFirst().getFirst().at();
    writeShared(DIRT_PLAN, new Cell(at, AIR, DIRT), CO_OWNERS, Map.of());
    StoredReceipt latest = writeShared(STONE_PLAN, new Cell(at, DIRT, STONE), CO_OWNERS, Map.of());
    PlanReading.Request first = whole.stage(0);
    StoredReceipt staged = applyFirstStage(first, at, first.cells().units());
    IndexView afterStage = IndexSites.view(site);
    Chunk chunk = Chunk.of(DIMENSION, at);
    assertEquals(
        IndexRecord.live(at, 1, 1, staged.number(), List.of(2, 3)), liveAt(afterStage, at));

    StoredReceipt released = releaseAgain(staged.number(), at);
    IndexView afterRelease = IndexSites.view(site);
    IndexRecord current = liveAt(afterRelease, at);
    assertEquals(IndexRecord.live(at, 1, 1, released.number(), List.of(3)), current);
    assertWritten(afterRelease, current, latest, STONE);

    StoredReceipt rollback = undoRelease(released);
    IndexView afterRollback = IndexSites.view(site);
    assertEquals(released.id(), ((StoredReceipt.Kind.Rollback) rollback.kind()).rollsBack());
    assertEquals(rollback.id(), afterRollback.manifest().receipt());
    assertEquals(afterStage.records(chunk), afterRollback.records(chunk));
    IndexRecord restored = liveAt(afterRollback, at);
    assertWritten(afterRollback, restored, latest, STONE);
  }

  @Test
  void anAdjacentSpanWithTheWrongRemainingShareDoesNotSupplyContent() throws IOException {
    Position at = new Position(32, 0, 0);
    writeShared(STONE_PLAN, new Cell(at, AIR, STONE), CO_OWNERS, Map.of());
    StoredReceipt released = releaseAgain(1, at);
    IndexView correct = IndexSites.view(site);
    Chunk chunk = Chunk.of(DIMENSION, at);
    // This span drops stay instead of gone. The receipt exists and the spans still meet exactly.
    IndexRecord falseShare = IndexRecord.live(at, 1, 1, released.number(), List.of(2, 4));
    var chunks = new TreeMap<>(correct.chunks());
    chunks.put(chunk.path(), List.of(correct.records(chunk).getFirst(), falseShare));
    var inconsistent = new IndexView(true, correct.manifest(), chunks, correct.acceptances());

    assertEquals(wrongPlan(released), expected(inconsistent, falseShare));
  }

  @Test
  void aPlannedReplacementCannotBorrowThePreviousSharesWrite() throws IOException {
    copyPlan("staged-released", STAGED);
    PlanReading.Request first = readPlan(STAGED).stage(0);
    List<List<Cell>> units = first.cells().units();
    Position at = units.getFirst().getFirst().at();
    writeShared(DIRT_PLAN, new Cell(at, AIR, DIRT), List.of("tuft"), Map.of());
    // The merge has the same owner and reduced share a release would leave, but the stage
    // planned a replacement at the cell. Its receipt is missing the replacement's write.
    StoredReceipt missingWrite = applyFirstStage(first, at, units.subList(1, units.size()));
    IndexView view = IndexSites.view(site);
    IndexRecord replacement = liveAt(view, at);
    assertEquals(IndexRecord.live(at, 1, 1, missingWrite.number()), replacement);
    assertEquals(wrongPlan(missingWrite), expected(view, replacement));
  }

  @Test
  void aReplacementByTheSameOwnerBreaksTheReleaseLineage() throws IOException {
    copyPlan("staged-released", STAGED);
    PlanReading.Request first = readPlan(STAGED).stage(0);
    List<List<Cell>> units = first.cells().units();
    Cell write = units.getFirst().getFirst();
    Position at = write.at();
    StoredReceipt build =
        writeShared(DIRT_PLAN, new Cell(at, AIR, write.expect()), List.of("tuft"), Map.of());
    StoredReceipt replace = applyFirstStage(first, at, units);
    IndexView view = IndexSites.view(site);
    IndexRecord live = liveAt(view, at);
    assertEquals(IndexRecord.live(at, 1, 1, replace.number()), live);
    assertEquals(
        List.of(
            IndexRecord.live(at, 1, 1, build.number(), List.of(2)).withUntil(replace.number()),
            live),
        view.records(Chunk.of(DIMENSION, at)).stream()
            .filter(record -> record.position().equals(at))
            .toList());

    assertEquals(Set.of(), history(view).retainedFrom(List.of(live), build.number()));
    assertWritten(view, live, replace, write.write());
  }

  @Test
  void aCoOwnedWriteKeepsItsMaskUntilTheShareIsReplaced() throws IOException {
    Position at = new Position(32, 0, 0);
    var oak = new Content.Plain("minecraft:oak_log", Map.of("axis", "x"));
    var turned = new Content.Plain(oak.block(), Map.of("axis", "z"));
    var masks = Map.of(oak.block(), new Mask(List.of("axis"), List.of(), List.of()));
    var snapshot = storeSnapshot(LOG_SNAPSHOT);
    var judge = new DriftJudge(site);
    assertTrue(new Equality(masks).matches(oak, turned));
    assertFalse(new Equality(Map.of()).matches(oak, turned));

    StoredReceipt base =
        writeShared(LOG_PLAN, new Cell(at, AIR, oak), List.of("gone", "stay"), masks);
    var store = new ReceiptStore(site);
    StoredReceipt paint =
        IndexSites.done(
            site,
            STONE_PLAN,
            id ->
                new TransactionRequest(
                    STONE_PLAN + ":" + id,
                    DIMENSION,
                    100,
                    Map.of(),
                    List.of(List.of(new Cell(at, oak, STONE)))));
    IndexSites.merge(
        site, paint, IndexSites.claiming(STONE_PLAN, store.request(paint), "gone", "shapes:glaze"));
    assertEquals(new DiffOutcome.Drifted(1, 1, List.of(paint.id()), 0), judge.diff(snapshot));

    StoredReceipt release = releaseAgain(paint.number(), at);
    IndexView view = IndexSites.view(site);
    IndexRecord retained = liveAt(view, at);
    assertEquals(release.number(), retained.since());
    assertEquals(List.of(view.manifest().elements().get("stay")), retained.coOwners());
    assertEquals(Set.of(at), history(view).retainedFrom(List.of(retained), base.number()));
    assertWritten(view, retained, base, oak);
    assertEquals(new DiffOutcome.Agrees(1), judge.diff(snapshot));

    Files.move(planPath(release.planId()), site.resolve("removed-release-plan"));
    assertEquals(
        new DiffOutcome.NotChecked(PlanReader.unreadable(release.planId(), Cause.UNKNOWN)),
        judge.diff(snapshot));

    StoredReceipt edit = writeShared(LOG_PLAN, new Cell(at, STONE, oak), List.of("stay"), Map.of());
    assertEquals(new DiffOutcome.Drifted(1, 1, List.of(edit.id()), 0), judge.diff(snapshot));
  }

  @Test
  void anAdoptedCellUsesTheEarlierWriteAtItsOwnPosition() throws IOException {
    var snapshot = storeSnapshot(ADOPTED_SNAPSHOT);
    copyPlan("adopt-all-in-place-released", ADOPTION);
    Position changed = new Position(0, -1, 0);
    // This snapshot has air at one of the four confirmed stone cells. Allow the transition
    // in the request that wrote that cell, while the newer request at its neighbor is exact.
    var masks =
        Map.of(
            STONE.block(), new Mask(List.of(), List.of(), List.of(AIR.block())),
            AIR.block(), new Mask(List.of(), List.of(), List.of(STONE.block())));
    writeShared(STONE_PLAN, new Cell(changed, AIR, STONE), List.of(), masks);
    writeShared(STONE_PLAN, new Cell(new Position(1, -1, 0), AIR, STONE), List.of(), Map.of());
    var store = new ReceiptStore(site);
    var chunk = List.of(receiptChunk(changed));
    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(ADOPTION, "sandbox", DIMENSION, chunk, chunk),
            NO_REVIEW);
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    StoredReceipt adopted = IndexSites.merge(site, done, readPlan(ADOPTION));
    IndexView view = IndexSites.view(site);
    IndexRecord record = liveAt(view, changed);
    assertEquals(
        new Outcome.Done<>(Map.of(record, new OwnershipHistory.Confirmed(adopted, STONE))),
        expected(view, record));
    assertEquals(new DiffOutcome.Agrees(4), new DriftJudge(site).diff(snapshot));
    // A planner asking what the record left compares the cell under the same masks.
    assertEquals(Set.of(changed), asLeft(snapshot, view, record));
  }

  @Test
  void aWrittenCellWhoseMaskedPropertyTheGameChangedIsStillAsItsReceiptLeftIt() throws IOException {
    Position at = new Position(32, 0, 0);
    var oak = new Content.Plain("minecraft:oak_log", Map.of("axis", "x"));
    var masks = Map.of(oak.block(), new Mask(List.of("axis"), List.of(), List.of()));
    writeShared(LOG_PLAN, new Cell(at, AIR, oak), List.of(), masks);
    IndexView view = IndexSites.view(site);

    // The snapshot has the log turned along z, which the mask of its request allows.
    assertEquals(Set.of(at), asLeft(storeSnapshot(LOG_SNAPSHOT), view, liveAt(view, at)));
  }

  @Test
  void noCellIsAsItsReceiptLeftItWhileAnotherReceiptIsOnlyPrepared() throws IOException {
    Position at = new Position(32, 0, 0);
    var turned = new Content.Plain("minecraft:oak_log", Map.of("axis", "z"));
    writeShared(LOG_PLAN, new Cell(at, AIR, turned), List.of(), Map.of());
    IndexView view = IndexSites.view(site);
    DigestPrefix snapshot = storeSnapshot(LOG_SNAPSHOT);
    assertEquals(Set.of(at), asLeft(snapshot, view, liveAt(view, at)));

    var cells = List.of(List.of(new Cell(new Position(33, 0, 0), AIR, STONE)));
    new ReceiptStore(site)
        .prepare(
            new ReceiptStore.ApplyInputs(
                STONE_PLAN, "live", List.of(), List.of(), List.of(), Optional.empty()),
            id -> new TransactionRequest(STONE_PLAN + ":" + id, DIMENSION, 100, Map.of(), cells));

    assertEquals(Set.of(), asLeft(snapshot, view, liveAt(view, at)));
  }

  @Test
  void aRecordThatCannotBeJudgedDoesNotStopTheOthers() throws IOException {
    Position carried = new Position(32, 0, 0);
    Position direct = new Position(33, 0, 0);
    writeShared(DIRT_PLAN, new Cell(carried, AIR, DIRT), CO_OWNERS, Map.of());
    StoredReceipt released = releaseAgain(1, carried);
    StoredReceipt written =
        writeShared(STONE_PLAN, new Cell(direct, AIR, STONE), List.of(), Map.of());
    // Only the release's plan says that it carried the share rather than replacing it.
    Files.move(planPath(released.planId()), site.resolve("removed-release-plan"));
    IndexView view = IndexSites.view(site);
    IndexRecord refused = liveAt(view, carried);
    IndexRecord judged = liveAt(view, direct);

    Map<IndexRecord, OwnershipHistory.Expected> established =
        history(view).established(List.of(refused, judged));

    assertEquals(Set.of(judged), established.keySet());
    assertEquals(written, established.get(judged).source());
  }

  @Test
  void theMatchingFirstStageConfirmsTheFooting() throws IOException {
    PlanReading.Accepted plan = copyStagedAdoption();
    StoredReceipt first = stagedReceipt(0);
    IndexView view = IndexSites.view(site);
    IndexRecord footing = liveAt(view, FOOTING);

    assertEquals(
        plan.stage(0),
        ReceiptPlan.match(new ReceiptStore(site), first, plan).orElseThrow().request());
    assertEquals(
        new Outcome.Done<>(Map.of(footing, new OwnershipHistory.Confirmed(first, STONE))),
        expected(view, footing));
  }

  @Test
  void aRelabeledSecondStageCannotConfirmTheFooting() throws IOException {
    PlanReading.Accepted plan = copyStagedAdoption();
    Path file = site.resolve("receipts/r-000000000002/receipt.json");
    String receipt = Files.readString(file).replace("\"stage\":1", "\"stage\":0");
    // Give the receipt the correct confirmation chunks while keeping the lever's durable request.
    Files.writeString(file, "{" + FOOTING_CHUNKS + receipt.substring(1));
    StoredReceipt relabeled = stagedReceipt(1);
    IndexView view = IndexSites.view(site);
    IndexRecord footing = liveAt(view, FOOTING);
    IndexRecord falseShare =
        IndexRecord.live(FOOTING, footing.role(), footing.element(), relabeled.number());
    Chunk chunk = Chunk.of(DIMENSION, FOOTING);
    var chunks = new TreeMap<>(view.chunks());
    chunks.put(
        chunk.path(),
        view.records(chunk).stream()
            .map(record -> record.equals(footing) ? falseShare : record)
            .toList());
    var inconsistent = new IndexView(true, view.manifest(), chunks, view.acceptances());

    assertEquals(wrongPlan(relabeled), expected(inconsistent, falseShare));
    assertTrue(ReceiptPlan.match(new ReceiptStore(site), relabeled, plan).isEmpty());
  }

  @Test
  void theFirstStageWithoutConfirmationChunksCannotConfirmTheFooting() throws IOException {
    PlanReading.Accepted plan = copyStagedAdoption();
    Path file = site.resolve("receipts/r-000000000001/receipt.json");
    Files.writeString(file, Files.readString(file).replace(FOOTING_CHUNKS, ""));
    StoredReceipt missingChunks = stagedReceipt(0);
    IndexView view = IndexSites.view(site);

    assertEquals(wrongPlan(missingChunks), expected(view, liveAt(view, FOOTING)));
    assertTrue(ReceiptPlan.match(new ReceiptStore(site), missingChunks, plan).isEmpty());
    assertEquals(
        wrongPlan(missingChunks), new DriftJudge(site).accept(storeSnapshot(ADOPTED_SNAPSHOT)));
    assertEquals(view, IndexSites.view(site));
  }

  private PlanReading.Accepted copyStagedAdoption() throws IOException {
    copyPlan("staged-adopt-lever", STAGED_ADOPTION);
    DamagedPlans.copyTree(
        FIXTURES.resolve("receipt/applied-staged-adopting/receipts"), site.resolve("receipts"));
    DamagedPlans.copyTree(
        FIXTURES.resolve("index/merged-staged-adopting/index"), site.resolve("index"));
    return readPlan(STAGED_ADOPTION);
  }

  private StoredReceipt stagedReceipt(int index) throws IOException {
    var accepted = (Outcome.Done<List<StoredReceipt>>) new ReceiptStore(site).checked();
    return accepted.value().get(index);
  }

  private DigestPrefix storeSnapshot(String digest) throws IOException {
    String file = digest + ".json";
    Path snapshots = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.copy(FIXTURES.resolve("index/snapshots").resolve(file), snapshots.resolve(file));
    return new DigestPrefix(digest);
  }

  /// Store the request and merge the shares the fixture write owns.
  private StoredReceipt writeShared(
      String id, Cell write, List<String> coOwners, Map<String, Mask> masks) throws IOException {
    var store = new ReceiptStore(site);
    var cells = List.of(List.of(write));
    StoredReceipt done =
        IndexSites.done(
            site,
            id,
            receipt -> new TransactionRequest(id + ":" + receipt, DIMENSION, 100, masks, cells));
    PlanReading.Accepted base = IndexSites.plan(id, store.request(done), "floor");
    var owners = new TreeSet<>(coOwners);
    owners.add("floor");
    var coOwned =
        new PlanReading.Accepted(
            base.planId(),
            base.dimension(),
            base.origin(),
            base.blocking(),
            new PlanReading.Cells(
                cells, List.of(), List.of(), base.cells().owners(), Map.of(write.at(), coOwners)),
            new PlanReading.Declared(owners, base.declared().roles()),
            base.supports(),
            base.staging(),
            base.releases(),
            base.floating(),
            base.metadata());
    return IndexSites.merge(site, done, coOwned);
  }

  /// Materialize the stage-zero receipt and its merge with the supplied transaction units.
  private StoredReceipt applyFirstStage(
      PlanReading.Request first, Position at, List<List<Cell>> units) throws IOException {
    var store = new ReceiptStore(site);
    var inputs =
        new ReceiptStore.ApplyInputs(
            first.planId(),
            "sandbox",
            List.of(),
            List.of(receiptChunk(at)),
            List.of(),
            Optional.empty());
    StoredReceipt prepared =
        store.prepareStage(
            inputs,
            0,
            NO_REVIEW,
            id ->
                new TransactionRequest(first.planId() + ":" + id, DIMENSION, 100, Map.of(), units));
    long size = prepared.sentRequest().cellCount();
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            size,
            size,
            new Progress.Done(3));
    return IndexSites.merge(
        site, store.complete(prepared, new StoredReceipt.Status.Done(result)), first);
  }

  /// This release is applied after the stage, so its plan must capture the new ownership boundary.
  private StoredReceipt releaseAgain(long through, Position at) throws IOException {
    Path source = planFixture("co-owner-only-release", RELEASE);
    var read =
        (ReadResult.Accepted)
            CanonicalJson.read(Files.readAllBytes(source.resolve("manifest.json")));
    var members = new TreeMap<>(((JsonObject) read.value()).members());
    var info = members.remove("info");
    members.remove("plan_id");
    members.put("released_through", new JsonInteger(through));
    String id = PlanReader.idOf(members);
    members.put("plan_id", new JsonString(id));
    members.put("info", info);
    DamagedPlans.copyTree(source, planPath(id));
    Files.write(
        planPath(id).resolve("manifest.json"), CanonicalJson.write(new JsonObject(members)));

    var store = new ReceiptStore(site);
    var inputs =
        new ReceiptStore.IndexOnlyInputs(
            id, "sandbox", DIMENSION, List.of(), List.of(receiptChunk(at)));
    StoredReceipt prepared = store.prepareIndexOnly(inputs, NO_REVIEW);
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    return IndexSites.merge(site, done, readPlan(id));
  }

  /// Reconcile a saved index-only rollback without sending anything to a server.
  private StoredReceipt undoRelease(StoredReceipt release) throws IOException {
    var store = new ReceiptStore(site);
    store.prepareUnsentRollback(
        release, "sandbox", new ReceiptStore.RollbackExtras(List.of(), NO_REVIEW));
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var read = (Outcome.Done<List<StoredReceipt>>) store.checked();
      var settled =
          (Outcome.Done<Reconciler.Settled>)
              new Reconciler(site, lock, store, "servers.json").run(read.value());
      List<StoredReceipt> receipts = settled.value().receipts();
      StoredReceipt rolledBack =
          receipts.stream()
              .filter(receipt -> receipt.id().equals(release.id()))
              .findFirst()
              .orElseThrow();
      assertInstanceOf(StoredReceipt.Status.RolledBack.class, rolledBack.status());
      assertTrue(receipts.getLast().indexAfter().isPresent());
      return receipts.getLast();
    }
  }

  /// Use the same accepted receipts and whole-index view that drift judgment would use.
  private Outcome<Map<IndexRecord, OwnershipHistory.Expected>> expected(
      IndexView view, IndexRecord record) throws IOException {
    return history(view).expected(List.of(record));
  }

  private void assertWritten(
      IndexView view, IndexRecord record, StoredReceipt source, Content content)
      throws IOException {
    var resolved =
        (Outcome.Done<Map<IndexRecord, OwnershipHistory.Expected>>) expected(view, record);
    var written = assertInstanceOf(OwnershipHistory.Written.class, resolved.value().get(record));
    assertEquals(source, written.source());
    assertEquals(content, written.content());
  }

  /// The cells that a planner takes to hold what the record's receipt left in the snapshot.
  private Set<Position> asLeft(DigestPrefix snapshot, IndexView view, IndexRecord record)
      throws IOException {
    var receipts = (Outcome.Done<List<StoredReceipt>>) new ReceiptStore(site).checked();
    var tiles = (Outcome.Done<SnapshotLoad>) new SnapshotStore(site).loadSnapshot(snapshot);
    return RecordedContent.asLeft(
        site, receipts.value(), view, tiles.value().snapshot(), List.of(record));
  }

  private OwnershipHistory history(IndexView view) throws IOException {
    var store = new ReceiptStore(site);
    var accepted = (Outcome.Done<List<StoredReceipt>>) store.checked();
    var receipts = new TreeMap<Long, StoredReceipt>();
    accepted.value().forEach(receipt -> receipts.put(receipt.number(), receipt));
    return new OwnershipHistory(site, store, view, receipts, DIMENSION);
  }

  private static IndexRecord liveAt(IndexView view, Position at) {
    return view.records(Chunk.of(DIMENSION, at)).stream()
        .filter(record -> record.position().equals(at) && record.isLive())
        .findFirst()
        .orElseThrow();
  }

  private static StoredReceipt.ConfirmChunk receiptChunk(Position at) {
    Chunk chunk = Chunk.of(DIMENSION, at);
    return new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz());
  }

  /// The refusal identifies the receipt whose plan cannot account for the record.
  private static <T> Outcome.Refused<T> wrongPlan(StoredReceipt since) {
    return new Outcome.Refused<>(
        List.of(
            new Finding.Named(
                Code.INDEX_DRIFT,
                Cause.WRONG_PLAN,
                new Place.WholeFile("receipts/" + since.id()),
                since.id())));
  }

  private PlanReading.Accepted readPlan(String id) throws IOException {
    return ((Reading.Accepted<PlanReading.Accepted>) PlanReader.read(site, id)).value();
  }

  private void copyPlan(String fixture, String id) throws IOException {
    DamagedPlans.copyTree(planFixture(fixture, id), planPath(id));
  }

  private static Path planFixture(String fixture, String id) {
    return FIXTURES.resolve("plan-directory").resolve(fixture).resolve(".ae/plans").resolve(id);
  }

  private Path planPath(String id) {
    return site.resolve(".ae/plans").resolve(id);
  }
}
