package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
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
  private static final String DIRT_PLAN = "p-0000000000000001";
  private static final String STONE_PLAN = "p-0000000000000002";
  private static final ReceiptStore.Review NO_REVIEW = new ReceiptStore.Review(Optional.empty());
  private static final List<String> CO_OWNERS = List.of("gone", "stay", "tuft");

  @TempDir Path site;

  @Test
  void aStageAndAReleaseCarryTheLatestWriteUntilTheReleaseIsUndone() throws IOException {
    copyPlan("staged-released", STAGED);
    PlanReading.Accepted whole = readPlan(STAGED);
    // The later stage writes at this position. The first stage only releases its co-owner.
    Position at = whole.stage(1).cells().units().getFirst().getFirst().at();
    writeShared(DIRT_PLAN, at, AIR, DIRT, CO_OWNERS);
    StoredReceipt latest = writeShared(STONE_PLAN, at, DIRT, STONE, CO_OWNERS);
    PlanReading.Accepted first = whole.stage(0);
    StoredReceipt staged = applyFirstStage(first, at, first.cells().units());
    IndexView afterStage = IndexSites.view(site);
    Chunk chunk = Chunk.of(DIMENSION, at);
    assertEquals(
        IndexRecord.live(at, 1, 1, staged.number(), List.of(2, 3)), liveAt(afterStage, at));

    StoredReceipt released = releaseAgain(staged.number(), at);
    IndexView afterRelease = IndexSites.view(site);
    IndexRecord current = liveAt(afterRelease, at);
    assertEquals(IndexRecord.live(at, 1, 1, released.number(), List.of(3)), current);
    assertEquals(
        new Outcome.Done<>(Map.of(current, new OwnershipHistory.Expected(latest, STONE))),
        expected(afterRelease, current));

    StoredReceipt rollback = undoRelease(released);
    IndexView afterRollback = IndexSites.view(site);
    assertEquals(released.id(), ((StoredReceipt.Kind.Rollback) rollback.kind()).rollsBack());
    assertEquals(rollback.id(), afterRollback.manifest().receipt());
    assertEquals(afterStage.records(chunk), afterRollback.records(chunk));
    IndexRecord restored = liveAt(afterRollback, at);
    assertEquals(
        new Outcome.Done<>(Map.of(restored, new OwnershipHistory.Expected(latest, STONE))),
        expected(afterRollback, restored));
  }

  @Test
  void anAdjacentSpanWithTheWrongRemainingShareDoesNotSupplyContent() throws IOException {
    Position at = new Position(32, 0, 0);
    writeShared(STONE_PLAN, at, AIR, STONE, CO_OWNERS);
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
    PlanReading.Accepted first = readPlan(STAGED).stage(0);
    List<List<Cell>> units = first.cells().units();
    Position at = units.getFirst().getFirst().at();
    writeShared(DIRT_PLAN, at, AIR, DIRT, List.of("tuft"));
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
    PlanReading.Accepted first = readPlan(STAGED).stage(0);
    List<List<Cell>> units = first.cells().units();
    Cell write = units.getFirst().getFirst();
    Position at = write.at();
    StoredReceipt build = writeShared(DIRT_PLAN, at, AIR, write.expect(), List.of("tuft"));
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
    assertEquals(
        new Outcome.Done<>(Map.of(live, new OwnershipHistory.Expected(replace, write.write()))),
        expected(view, live));
  }

  /// Give two real receipts the same share so only the latest write can establish its content.
  private StoredReceipt writeShared(
      String id, Position at, Content from, Content to, List<String> coOwners) throws IOException {
    var store = new ReceiptStore(site);
    var cells = List.of(List.of(new Cell(at, from, to)));
    StoredReceipt done =
        IndexSites.done(
            site,
            id,
            receipt -> new TransactionRequest(id + ":" + receipt, DIMENSION, 100, Map.of(), cells));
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
                cells, List.of(), List.of(), base.cells().owners(), Map.of(at, coOwners)),
            new PlanReading.Declared(owners, base.declared().roles()),
            base.supports(),
            base.staging(),
            base.releases(),
            base.metadata());
    return IndexSites.merge(site, done, coOwned);
  }

  /// Materialize the stage-zero receipt and its merge with the supplied transaction units.
  private StoredReceipt applyFirstStage(
      PlanReading.Accepted first, Position at, List<List<Cell>> units) throws IOException {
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

  /// Neither valid receipt syntax nor adjoining ownership spans can vouch for a missing write.
  private static Outcome<Map<IndexRecord, OwnershipHistory.Expected>> wrongPlan(
      StoredReceipt since) {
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
