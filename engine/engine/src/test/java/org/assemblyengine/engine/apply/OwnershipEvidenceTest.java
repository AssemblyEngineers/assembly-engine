package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DiffOutcome;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.DriftAccepted;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.Verification;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins claim coverage, timing and acceptance evidence across check and index diff.
class OwnershipEvidenceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String PLAN = "p-992437b4bcb6525f";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  @TempDir Path site;

  @Test
  void aPartlyClaimedBuildCanLandWhileDriftStillNeedsEvidenceOfTheClaims() throws IOException {
    DamagedPlans.copyTree(FIXTURES.resolve("plan-directory/door-and-floor-removed"), site);
    DamagedPlans.copyTree(
        FIXTURES.resolve("receipt/doorway-twice-claimed/receipts"), site.resolve("receipts"));
    DamagedPlans.copyTree(FIXTURES.resolve("index/merged-claim/index"), site.resolve("index"));
    Snapshot held =
        readSnapshot("fd3bebf6fc184bdbd298d5ea534a65296783782e7d2c11714e4de79076ecfbc7");
    var atFinish =
        new Snapshot(
            held.dimension(), 1728003, held.minY(), held.height(), held.box(), held.chunks());
    DigestPrefix boundary = store(atFinish);
    var verifier = new Verifier(site);
    var drift = new DriftJudge(site);
    var landed =
        new Verification.Landed(PLAN, List.of(), Optional.of(new Verification.Claims(2, 1)));

    assertEquals(landed, verifier.verify(FIRST, boundary));
    assertEquals(
        new DiffOutcome.NotChecked(
            new Finding.Named(
                Code.INDEX_DRIFT,
                Cause.EARLY_SNAPSHOT,
                new Place.WholeFile("receipts/" + FIRST),
                FIRST)),
        drift.diff(boundary));

    DigestPrefix after = store(held);
    assertEquals(landed, verifier.verify(FIRST, after));
    // The two cells the build check set aside differ from the claim receipt's writes.
    assertEquals(new DiffOutcome.Drifted(2, 3, List.of(SECOND), 0), drift.diff(after));
  }

  @Test
  void acceptingPartialDriftKeepsCellOrderAndPreservesUnreadAndMatchingRecords()
      throws IOException {
    DigestPrefix snapshot =
        store(readSnapshot("34901d16ee6dd056eeeaa47764ae875a81f9ee006afcc9a3f560ccc6bfa6cd90"));
    var earlier = new Position(4, 1, 0);
    var later = new Position(1, 1, 0);
    var matching = new Position(2, 1, 0);
    var unread = new Position(16, 1, 0);
    merged(List.of(new Cell(earlier, AIR, STONE), new Cell(unread, AIR, STONE)));
    merged(List.of(new Cell(later, AIR, STONE), new Cell(matching, STONE, AIR)));
    var drift = new DriftJudge(site);

    assertEquals(new DiffOutcome.Drifted(2, 3, List.of(FIRST, SECOND), 1), drift.diff(snapshot));
    assertEquals(
        new Outcome.Done<>(new DriftAccepted(2, Optional.of("a-000000000001"))),
        drift.accept(snapshot));

    IndexView view = IndexSites.view(site);
    assertEquals(
        List.of(
            new IndexAcceptance.Accepted(
                later, List.of(), "floor", STONE, AIR, "core:base", SECOND),
            new IndexAcceptance.Accepted(
                earlier, List.of(), "floor", STONE, AIR, "core:base", FIRST)),
        view.acceptances().getFirst().records());
    assertEquals(
        List.of(matching, unread),
        view.chunks().values().stream().flatMap(List::stream).map(IndexRecord::position).toList());
  }

  private void merged(List<Cell> cells) throws IOException {
    StoredReceipt receipt =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(cells)));
    IndexSites.merge(
        site, receipt, IndexSites.plan(PLAN, new ReceiptStore(site).request(receipt), "floor"));
  }

  private static Snapshot readSnapshot(String digest) throws IOException {
    byte[] bytes = Files.readAllBytes(FIXTURES.resolve("check/snapshots/" + digest + ".json"));
    return switch (Snapshot.read(bytes)) {
      case Parsed.Accepted<Snapshot> accepted -> accepted.value();
      case Parsed.Invalid<Snapshot> invalid -> throw new AssertionError(invalid.refusal());
    };
  }

  private DigestPrefix store(Snapshot snapshot) throws IOException {
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    Path stored = site.resolve(StoredKind.SNAPSHOT.path(digest));
    Files.createDirectories(stored.getParent());
    Files.write(stored, bytes);
    return new DigestPrefix(digest);
  }
}
