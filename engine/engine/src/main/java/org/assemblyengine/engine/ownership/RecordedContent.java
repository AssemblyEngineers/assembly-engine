package org.assemblyengine.engine.ownership;

import static org.assemblyengine.engine.ownership.OwnershipHistory.receipt;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.OwnershipHistory.Confirmed;
import org.assemblyengine.engine.ownership.OwnershipHistory.Expected;
import org.assemblyengine.engine.ownership.OwnershipHistory.Written;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
import org.assemblyengine.engine.receipt.ReceiptMetadata;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// What the records of the ownership index say their cells hold, compared with a snapshot. `ae
/// index diff` judges the live records by it, and a plan counts a floating block as the design's by
/// it and a deleted element's block as gone, so they cannot disagree. A written share keeps its
/// write's masks across releases. An adopted share uses the masks of the latest successful write at
/// the cell before confirmation, or exact equality if there is none.
public final class RecordedContent {
  private static final Equality EXACT = new Equality(Map.of());

  private RecordedContent() {}

  /// The cells of the records that hold, in the snapshot, what the record's receipt left. A record
  /// that cannot be judged gives no cell: every record while a receipt is not merged into the
  /// index, one a later scoped claim retains, and one whose receipts or plan do not account for it.
  /// It takes no lock and writes nothing.
  ///
  /// @param site the directory of the site
  /// @param receipts the receipts of the store
  /// @param view the index the records were read from, with their chunks
  /// @param records live records of cells in the snapshot's dimension
  /// @throws EngineIoException when a request or a plan of a receipt cannot be read
  public static Set<Position> asLeft(
      Path site,
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    return asLeft(new ReceiptStore(site), receipts, view, snapshot, records);
  }

  /// Checks the world records against the exact requests and plans of their receipts.
  public static Set<Position> asLeft(
      WorldView layout,
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    return asLeft(new ReceiptStore(layout), receipts, view, snapshot, records);
  }

  /// Unmerged history cannot establish what a record left at its position.
  private static Set<Position> asLeft(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    if (records.isEmpty() || receipts.stream().anyMatch(RecordedContent::unmerged)) {
      return Set.of();
    }

    Accounted accounted =
        accounted(
            store,
            receipts,
            view,
            unretained(view, records, snapshot.dimension()),
            snapshot.dimension());

    var cells = WorldFaults.view(snapshot);
    var held = new LinkedHashSet<Position>();
    accounted
        .expected()
        .forEach((record, want) -> {
          Position at = record.position();
          Optional<Content> found = cells.contentAt(Coordinates.fromSync(at));
          if (found
              .filter(content ->
                  !drifted(want, content, at, accounted.adoptionMasks(), accounted.air(record)))
              .isPresent()) {
            held.add(at);
          }
        });
    return held;
  }

  /// The records whose blocks are gone for certain, for a plan that must not give up a block that
  /// may still stand. No record is gone while a receipt is not merged into the index. A record a
  /// later scoped claim retains is gone, since what the cell holds belongs to the claim. Any other
  /// is gone only when its receipts account for it, the snapshot is later than each of them and
  /// than every merged rollback, and the snapshot gives the cell other content than they left
  /// there. It takes no lock and writes nothing.
  ///
  /// @param site the directory of the site
  /// @param receipts the receipts of the store
  /// @param view the index the records were read from, with their chunks
  /// @param records live records of cells in the snapshot's dimension
  /// @throws EngineIoException when a request or a plan of a receipt cannot be read
  public static Set<IndexRecord> gone(
      Path site,
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    return gone(new ReceiptStore(site), receipts, receipts, view, snapshot, records);
  }

  /// Checks drift against the world history that established these records.
  public static Set<IndexRecord> gone(
      WorldView layout,
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    return gone(layout, receipts, receipts, view, snapshot, records);
  }

  /// A shared plan needs checked bodies for the records it judges, but any indexed inverse can
  /// invalidate the snapshot. Use the complete checked sequence for that question.
  public static Set<IndexRecord> gone(
      WorldView layout,
      List<StoredReceipt> receipts,
      List<? extends ReceiptIdentity> sequence,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    return gone(new ReceiptStore(layout), receipts, sequence, view, snapshot, records);
  }

  /// A later rollback can invalidate the snapshot even after its ownership records disappear.
  private static Set<IndexRecord> gone(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      List<? extends ReceiptIdentity> sequence,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    if (records.isEmpty() || receipts.stream().anyMatch(RecordedContent::unmerged)) {
      return Set.of();
    }

    List<IndexRecord> unretained = unretained(view, records, snapshot.dimension());
    var gone = new LinkedHashSet<>(records);
    gone.removeAll(new LinkedHashSet<>(unretained));
    long tick = snapshot.tick();
    // A rollback takes its records out of the index, so no record says that it may have changed
    // the cells after the snapshot.
    boolean rolledBackSince =
        sequence.stream()
            .anyMatch(receipt ->
                receipt.kind() instanceof StoredReceipt.Kind.Rollback
                    && receipt.indexAfter().isPresent()
                    && finishedBy(receipt, tick));
    if (rolledBackSince) {
      return gone;
    }

    Accounted accounted = accounted(store, receipts, view, unretained, snapshot.dimension());
    var cells = WorldFaults.view(snapshot);
    accounted
        .expected()
        .forEach((record, want) -> {
          Position at = record.position();
          boolean early =
              finishedBy(receipt(accounted.byNumber(), record.since()), tick)
                  || finishedBy(want.source(), tick);
          if (!early
              && cells
                  .read(Coordinates.fromSync(at))
                  .filter(content ->
                      drifted(want, content, at, accounted.adoptionMasks(), accounted.air(record)))
                  .isPresent()) {
            gone.add(record);
          }
        });
    return gone;
  }

  /// Whether the snapshot's tick is at most the game time of the tick in which the receipt's
  /// transaction reached `done`. The reader accepts a receipt with `index` only when it is `done`,
  /// or `rolled_back` after it was. An index-only receipt sent no transaction, so it never finished
  /// at a tick a snapshot could precede.
  public static boolean finishedBy(ReceiptIdentity receipt, long snapshotTick) {
    if ((receipt instanceof StoredReceipt stored && stored.indexOnly())
        || (receipt instanceof ReceiptMetadata metadata && metadata.request().isEmpty())) {
      return false;
    }

    Optional<TransactionState> result =
        switch (receipt.status()) {
          case StoredReceipt.Status.Done done -> done.result();
          case StoredReceipt.Status.RolledBack rolledBack -> rolledBack.result();
          case StoredReceipt.Status.Prepared _,
              StoredReceipt.Status.Failed _,
              StoredReceipt.Status.FailedUnanswered _ ->
              Optional.empty();
        };

    return result
        .flatMap(state ->
            state.progress() instanceof Progress.Done ended
                ? Optional.of(ended.finishedTick())
                : Optional.empty())
        .map(finishedTick -> snapshotTick <= finishedTick)
        .orElseThrow(() ->
            new EngineFault(
                "index-receipts-finished", receipt.id() + " has no finished_tick in its result"));
  }

  /// What the receipts say a set of records' cells hold, and how to compare the adopted ones.
  private record Accounted(
      Map<IndexRecord, Expected> expected,
      Map<Long, Map<Position, Equality>> adoptionMasks,
      Set<Integer> runningWater,
      NavigableMap<Long, StoredReceipt> byNumber) {
    Air air(IndexRecord record) {
      return runningWater.contains(record.role()) ? Air.RUNNING_WATER : Air.EXACT;
    }
  }

  /// Traces each record to the receipt that established what its cell holds, leaving out those the
  /// receipts and plans do not account for.
  private static Accounted accounted(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      IndexView view,
      List<IndexRecord> records,
      String dimension)
      throws EngineIoException {
    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var history = new OwnershipHistory(store, view, byNumber, dimension);
    Map<IndexRecord, Expected> expected = history.established(records);
    var adoptionMasks =
        confirmationMasks(store::walk, byNumber, confirmationPositions(expected), dimension);
    return new Accounted(expected, adoptionMasks, view.runningWaterRoles(), byNumber);
  }

  /// The records that no later scoped claim retains, which are those that say what a cell holds.
  private static List<IndexRecord> unretained(
      IndexView view, List<IndexRecord> records, String dimension) {
    Set<Integer> scoped = view.scopedRoles();
    var claims = new LinkedHashMap<Chunk, ScopedClaims>();
    return records.stream()
        .filter(record ->
            !claims
                .computeIfAbsent(
                    Chunk.of(dimension, record.position()),
                    chunk -> ScopedClaims.in(view.records(chunk), scoped))
                .retains(record))
        .toList();
  }

  /// Whether the index does not show yet what the receipt did to the world.
  public static boolean unmerged(StoredReceipt receipt) {
    return receipt.indexAfter().isEmpty()
        && (receipt.status() instanceof StoredReceipt.Status.Prepared
            || receipt.status() instanceof StoredReceipt.Status.Done);
  }

  /// A later release does not move the boundary for finding a confirmed cell's last write.
  public static Map<Long, Set<Position>> confirmationPositions(
      Map<IndexRecord, Expected> expected) {
    var positions = new LinkedHashMap<Long, Set<Position>>();
    expected.forEach((record, content) -> {
      if (content instanceof Confirmed confirmed) {
        positions
            .computeIfAbsent(confirmed.source().number(), _ -> new LinkedHashSet<>())
            .add(record.position());
      }
    });
    return positions;
  }

  /// Solver evidence uses the actual written block, even when the role admits running water.
  public static boolean drifted(
      Expected expected,
      Content found,
      Position at,
      Map<Long, Map<Position, Equality>> adoptionMasks) {
    return drifted(expected, found, at, adoptionMasks, Air.EXACT);
  }

  /// A written share's equality is already established. Only an adoption uses historical masks.
  public static boolean drifted(
      Expected expected,
      Content found,
      Position at,
      Map<Long, Map<Position, Equality>> adoptionMasks,
      Air air) {
    Equality equality =
        switch (expected) {
          case Written written -> written.equality();
          case Confirmed confirmed ->
              adoptionMasks
                  .getOrDefault(confirmed.source().number(), Map.of())
                  .getOrDefault(at, EXACT);
        };
    Content wanted =
        expected instanceof Confirmed
            ? ContentEquality.adopted(expected.content(), air)
            : expected.content();
    return !ContentEquality.holds(equality, found, wanted, air);
  }

  /// Walks the cells of the request of a receipt, as [ReceiptStore#walk] does.
  @FunctionalInterface
  public interface Walk {
    /// Gives each cell of the receipt's request to `cells`, and says which dimension they are in
    /// and which masks the request has.
    ReceiptStore.Walked cells(StoredReceipt receipt, Consumer<Cell> cells) throws EngineIoException;
  }

  /// For each confirmation, find the latest done request that wrote the cell in its dimension
  /// before adoption. A confirmation with no such write has no entry and is compared exactly.
  public static Map<Long, Map<Position, Equality>> confirmationMasks(
      Walk walk,
      NavigableMap<Long, StoredReceipt> byNumber,
      Map<Long, Set<Position>> confirmations,
      String dimension)
      throws EngineIoException {
    return confirmationMasks(walk, byNumber, confirmations, dimension, _ -> {});
  }

  /// Report the exact source of each inherited mask so a handover keeps the write's time boundary.
  public static Map<Long, Map<Position, Equality>> confirmationMasks(
      Walk walk,
      NavigableMap<Long, StoredReceipt> byNumber,
      Map<Long, Set<Position>> confirmations,
      String dimension,
      Consumer<StoredReceipt> source)
      throws EngineIoException {
    if (confirmations.isEmpty()) {
      return Map.of();
    }
    var unmatched = new TreeMap<Long, Set<Position>>();
    confirmations.forEach((confirmedAt, at) -> unmatched.put(confirmedAt, new LinkedHashSet<>(at)));
    var masks = new TreeMap<Long, Map<Position, Equality>>();

    for (StoredReceipt receipt :
        byNumber.headMap(unmatched.lastKey(), false).descendingMap().values()) {
      if (receipt.indexOnly() || !(receipt.status() instanceof StoredReceipt.Status.Done)) {
        continue;
      }
      var later = unmatched.tailMap(receipt.number(), false);
      var wanted = new LinkedHashSet<Position>();
      later.values().forEach(wanted::addAll);
      if (wanted.isEmpty()) {
        continue;
      }

      var hit = new LinkedHashSet<Position>();
      ReceiptStore.Walked walked =
          walk.cells(
              receipt,
              cell -> {
                if (wanted.contains(cell.at())) {
                  hit.add(cell.at());
                }
              });
      if (!walked.dimension().equals(dimension)) {
        continue;
      }

      if (!hit.isEmpty()) source.accept(receipt);
      var equality = new Equality(walked.masks());
      for (var entry : later.entrySet()) {
        var matched = new LinkedHashSet<>(entry.getValue());
        matched.retainAll(hit);
        matched.forEach(at ->
            masks.computeIfAbsent(entry.getKey(), _ -> new LinkedHashMap<>()).put(at, equality));
        entry.getValue().removeAll(matched);
      }
    }

    return masks;
  }
}
