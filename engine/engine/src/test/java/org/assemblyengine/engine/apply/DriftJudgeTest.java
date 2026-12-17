package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the stops of the judgment of drift that need two receipts, or a plan the site holds, which
/// the conformance fixtures of the ownership index cannot show with the plans they hold: an
/// unreadable plan, `AE5006`, is the one of the lowest receipt id, and `AE5005` `wrong_plan` stops
/// a record whose plan is readable but has no `confirm` cell at its position.
class DriftJudgeTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  // The stored snapshot of the check fixtures that reads the chunk [0, 0] from y -64 up, read at a
  // tick after the receipts finished.
  private static final String SNAPSHOT =
      "34901d16ee6dd056eeeaa47764ae875a81f9ee006afcc9a3f560ccc6bfa6cd90.json";
  private static final String PLAN = "p-e4747f74a8ae269a";
  // The plan of the one-box plan directory fixture, which has no `confirm` cell.
  private static final String ONE_BOX = "p-fa33de085ac59a25";
  private static final StoredReceipt.ConfirmChunk NEAR_CHUNK = new StoredReceipt.ConfirmChunk(0, 0);

  @TempDir Path site;

  @BeforeEach
  void storeSnapshot() throws IOException {
    Path snapshots = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.copy(FIXTURES.resolve("check/snapshots").resolve(SNAPSHOT), snapshots.resolve(SNAPSHOT));
  }

  // Writes an apply receipt of a plan that sets stone at the cell it writes and adopts the cell
  // beside it, done and merged into the index, as `ae apply` leaves it.
  private void applied(String planId, Position written, Position adopted) throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    ReceiptStore.RequestBuilder request =
        id ->
            new TransactionRequest(
                planId + ":" + id,
                "minecraft:overworld",
                1728600,
                Map.of(),
                List.of(List.of(new Cell(written, air, stone))));

    StoredReceipt done = IndexSites.done(site, planId, List.of(NEAR_CHUNK), request);
    var store = new ReceiptStore(site);
    IndexSites.merge(
        site, done, IndexSites.adopting(planId, store.request(done), "floor", List.of(adopted)));
  }

  // Writes an apply receipt of one cell at the origin to the content, done and merged into the
  // index,
  // as a scoped claim of `paint` under `shapes:glaze` when `claim` is true and as `floor`'s write
  // under `core:base` otherwise.
  private void wrote(Content to, boolean claim) throws IOException {
    StoredReceipt done = IndexSites.done(site, PLAN, writing(to));
    var store = new ReceiptStore(site);
    IndexSites.merge(
        site,
        done,
        claim
            ? IndexSites.claiming(PLAN, store.request(done), "paint", "shapes:glaze")
            : IndexSites.plan(PLAN, store.request(done), "floor"));
  }

  // The request of a cell at the origin that air becomes the content in.
  private static ReceiptStore.RequestBuilder writing(Content to) {
    var air = new Content.Plain("minecraft:air", Map.of());
    return id ->
        new TransactionRequest(
            PLAN + ":" + id,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(new Position(0, 0, 0), air, to))));
  }

  @Test
  void acceptCompletesAPendingChangeOfTheIndexBeforeItJudges() throws Exception {
    // A stop left the merge of the receipt staged, so the index holds no record of it yet, and the
    // snapshot holds stone where the receipt wrote gravel. Accepting finds the record to retire
    // only once it has completed the change.
    StoredReceipt done =
        IndexSites.done(site, PLAN, writing(new Content.Plain("minecraft:gravel", Map.of())));
    IndexSites.leavePendingMerge(
        site, done, IndexSites.plan(PLAN, new ReceiptStore(site).request(done), "floor"));

    assertEquals(
        new Outcome.Done<>(new DriftAccepted(1, Optional.of("a-000000000001"))),
        new DriftJudge(site).accept(new DigestPrefix("34901d16")));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    assertTrue(
        Files.readString(site.resolve("receipts/r-000000000001/receipt.json"))
            .contains("\"index\""));
  }

  @Test
  void aRecordAScopedClaimRetainsIsNotJudgedAndOnlyTheClaimsContentIsExpected() throws Exception {
    // The first receipt wrote dirt, which the snapshot does not hold, and the claim after it wrote
    // the stone that the snapshot holds: the claim wrote the cell last.
    wrote(new Content.Plain("minecraft:dirt", Map.of()), false);
    wrote(new Content.Plain("minecraft:stone", Map.of()), true);

    assertEquals(new DiffOutcome.Agrees(1), diff());
  }

  @Test
  void aClaimThatLostItsContentDriftsAloneAndAcceptingRetiresOnlyItsRecord() throws Exception {
    wrote(new Content.Plain("minecraft:dirt", Map.of()), false);
    wrote(new Content.Plain("minecraft:gravel", Map.of()), true);

    assertEquals(new DiffOutcome.Drifted(1, 1, List.of("r-000000000002"), 0), diff());
    assertEquals(
        new Outcome.Done<>(new DriftAccepted(1, Optional.of("a-000000000001"))),
        new DriftJudge(site).accept(new DigestPrefix("34901d16")));
    // The record of the first receipt under core:base is still live.
    var records = IndexSites.view(site).chunks().values().iterator().next();
    assertEquals(1, records.size());
    assertEquals(1L, records.getFirst().since());
    assertEquals(true, records.getFirst().isLive());
  }

  @Test
  void aRecordAnUnscopedWriteRetiredIsNotJudgedEither() throws Exception {
    wrote(new Content.Plain("minecraft:dirt", Map.of()), false);
    wrote(new Content.Plain("minecraft:stone", Map.of()), false);

    assertEquals(new DiffOutcome.Agrees(1), diff());
  }

  @Test
  void aMissingSnapshotStopsBothOperationsWithItsFinding() throws Exception {
    wrote(new Content.Plain("minecraft:stone", Map.of()), false);
    var prefix = new DigestPrefix("abcd");
    var finding = new Finding.Named(Code.STORED_FILE, Cause.UNKNOWN, Place.NONE, "abcd");
    var judge = new DriftJudge(site);

    assertEquals(new DiffOutcome.NotChecked(finding), judge.diff(prefix));
    assertEquals(new Outcome.Refused<>(List.of(finding)), judge.accept(prefix));
  }

  private DiffOutcome diff() throws Exception {
    return new DriftJudge(site).diff(new DigestPrefix("34901d16"));
  }

  private static void assertStopsAt(DiffOutcome outcome, Code code, Cause cause, String name) {
    var notChecked = assertInstanceOf(DiffOutcome.NotChecked.class, outcome);
    var finding = assertInstanceOf(Finding.Named.class, notChecked.finding());

    assertEquals(code, finding.code());
    assertEquals(cause, finding.cause());
    assertEquals(name, finding.name());
  }

  @Test
  void aMissingPlanIsNamedByTheLowestReceiptThatHasOne() throws Exception {
    // Each apply adopts a cell its request has no cell at, and the site holds no plan to read it
    // from, so both receipts are unreadable, each for a plan of its own.
    applied(PLAN, new Position(0, 0, 0), new Position(1, 0, 0));
    applied(ONE_BOX, new Position(2, 0, 0), new Position(3, 0, 0));

    assertStopsAt(diff(), Code.PLAN_UNREADABLE, Cause.UNKNOWN, PLAN);
  }

  @Test
  void aPlanTheReaderRefusesStopsBothOperationsWithTheReadersCause() throws Exception {
    applied(ONE_BOX, new Position(0, 0, 0), new Position(1, 0, 0));
    DamagedPlans.put(site, ONE_BOX);
    var prefix = new DigestPrefix("34901d16");
    var expected =
        new Finding.Named(
            Code.PLAN_UNREADABLE,
            Cause.INVALID_MEMBERS,
            new Place.WholeFile(".ae/plans/" + ONE_BOX),
            ONE_BOX);
    var judge = new DriftJudge(site);

    assertEquals(new DiffOutcome.NotChecked(expected), judge.diff(prefix));
    assertEquals(new Outcome.Refused<>(List.of(expected)), judge.accept(prefix));
  }

  @Test
  void aReadablePlanWithoutTheConfirmCellStopsTheJudgment() throws Exception {
    // The merge recorded an owner at the adopted cell, but the plan the site holds for the receipt
    // is one that adopts nothing.
    applied(ONE_BOX, new Position(0, 0, 0), new Position(1, 0, 0));
    DamagedPlans.copyTree(
        FIXTURES.resolve("plan-directory/one-box/.ae/plans").resolve(ONE_BOX),
        site.resolve(".ae/plans").resolve(ONE_BOX));

    assertStopsAt(diff(), Code.INDEX_DRIFT, Cause.WRONG_PLAN, "r-000000000001");
  }

  @Test
  void acceptTakesTheIndexLockBeforeReadingTheReceiptStore() throws Exception {
    Files.writeString(site.resolve("receipts"), "not a directory");

    try (IndexFiles.Lock _ = IndexFiles.lock(site)) {
      assertThrows(
          OverlappingFileLockException.class,
          () -> new DriftJudge(site).accept(new DigestPrefix("34901d16")));
    }
  }
}
