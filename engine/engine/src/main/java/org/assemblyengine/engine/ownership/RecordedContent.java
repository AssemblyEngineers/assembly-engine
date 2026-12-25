package org.assemblyengine.engine.ownership;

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
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.OwnershipHistory.Confirmed;
import org.assemblyengine.engine.ownership.OwnershipHistory.Expected;
import org.assemblyengine.engine.ownership.OwnershipHistory.Written;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// What the records of the ownership index say their cells hold, compared with a snapshot. `ae
/// index diff` judges the live records by it, and a plan counts a floating block as the design's by
/// it, so the two cannot disagree. A written share keeps its write's masks across releases. An
/// adopted share uses the masks of the latest successful write at the cell before confirmation, or
/// exact equality if there is none.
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
    if (records.isEmpty() || receipts.stream().anyMatch(RecordedContent::unmerged)) {
      return Set.of();
    }

    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var store = new ReceiptStore(site);
    var history = new OwnershipHistory(site, store, view, byNumber, snapshot.dimension());
    Map<IndexRecord, Expected> expected =
        history.established(unretained(view, records, snapshot.dimension()));
    var adoptionMasks =
        confirmationMasks(
            store::walk, byNumber, confirmationPositions(expected), snapshot.dimension());

    var cells = WorldFaults.view(snapshot);
    var held = new LinkedHashSet<Position>();
    expected.forEach((record, want) -> {
      Position at = record.position();
      Optional<Content> found = cells.contentAt(Coordinates.fromSync(at));
      if (found.filter(content -> !drifted(want, content, at, adoptionMasks)).isPresent()) {
        held.add(at);
      }
    });
    return held;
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

  /// A written share's equality is already established. Only an adoption uses historical masks.
  public static boolean drifted(
      Expected expected,
      Content found,
      Position at,
      Map<Long, Map<Position, Equality>> adoptionMasks) {
    Equality equality =
        switch (expected) {
          case Written written -> written.equality();
          case Confirmed confirmed ->
              adoptionMasks
                  .getOrDefault(confirmed.source().number(), Map.of())
                  .getOrDefault(at, EXACT);
        };
    return !ContentEquality.equal(equality, found, expected.content());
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
