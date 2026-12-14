package org.assemblyengine.engine.apply;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Position;

/// Finds later applies whose writes, supports or ownership a rollback would overwrite or
/// invalidate. The rollback declines when any query answers yes, so these queries only read
/// evidence from the receipt store and the ownership index.
///
/// The questions about the store and about the index have different evidence. A later apply that
/// wrote the same cell shows in the store as a request with a cell there; the index shows a later
/// claim or a record retired after the receipt merged. Rollback asks them in the order that
/// [Rollbacker] documents, because the first that holds names the refusal.
final class RollbackDependents {
  private RollbackDependents() {}

  /// Whether a `done` apply receipt with a higher id has a request of the same dimension with a
  /// cell at a position of this one's.
  static boolean touchedByStore(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      StoredReceipt applied,
      Rollbacker.Cells cells)
      throws EngineIoException {
    return touchedByStore(store, receipts, applied, cells.dimension(), cells.positions());
  }

  /// Only a completed apply in this dimension can supersede the applied receipt's cells.
  private static boolean touchedByStore(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      StoredReceipt applied,
      String dimension,
      Set<Position> positions)
      throws EngineIoException {
    long number = applied.number();
    for (StoredReceipt later : receipts) {
      if (later.number() > number
          && later.kind() instanceof StoredReceipt.Kind.Apply
          && later.status() instanceof StoredReceipt.Status.Done
          && store.hasCellIn(later, dimension, positions)) {
        return true;
      }
    }

    return false;
  }

  /// Later ownerless writes can leave no index evidence at a released position. The receipt's
  /// tombstones delimit the positions an unmerge could revive in its release chunks.
  static boolean releasedCellsTouchedByStore(
      IndexView view,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      StoredReceipt applied,
      Rollbacker.Cells cells)
      throws EngineIoException {
    long number = applied.number();
    var retired = new LinkedHashSet<Position>();
    for (String path : cells.released()) {
      for (IndexRecord record : view.chunks().getOrDefault(path, List.of())) {
        if (record.until() == number) {
          retired.add(record.position());
        }
      }
    }
    return !retired.isEmpty()
        && touchedByStore(store, receipts, applied, cells.dimension(), retired);
  }

  /// The id of the first later apply receipt, in order of id, that is `done` and keeps in its
  /// `supports` a position of this one's request in the same dimension: a block it placed stands
  /// on, hangs from or is attached to a cell the rollback would write back. A receipt keeps no
  /// traits and a rollback reads no plan, so this compares positions. A receipt holds no `supports`
  /// in memory, so each candidate's are read from its file, one candidate at a time.
  static Optional<String> dependentByStore(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      StoredReceipt applied,
      Rollbacker.Cells cells)
      throws EngineIoException {
    StoredReceipt first = null;
    for (StoredReceipt later : receipts) {
      boolean candidate =
          later.number() > applied.number()
              && later.status() instanceof StoredReceipt.Status.Done
              && (first == null || later.number() < first.number());
      if (candidate
          && later.kind() instanceof StoredReceipt.Kind.Apply
          && store.hasSupportIn(later, cells.positions())
          && store.walk(later, _ -> {}).dimension().equals(cells.dimension())) {
        first = later;
      }
    }

    return Optional.ofNullable(first).map(StoredReceipt::id);
  }

  /// Whether a chunk of the rollback holds a live record of a scoped role at a position of the
  /// request that a later receipt merged: an active scoped claim on a cell the receipt wrote.
  static boolean claimedInIndex(IndexView view, StoredReceipt applied, Rollbacker.Cells cells) {
    Set<Integer> scoped = view.scopedRoles();
    for (Chunk chunk : cells.chunks()) {
      for (IndexRecord record : view.records(chunk)) {
        if (record.isLive()
            && scoped.contains(record.role())
            && record.since() > applied.number()
            && cells.positions().contains(record.position())) {
          return true;
        }
      }
    }

    return false;
  }

  /// Whether a chunk of the rollback holds a record that a later receipt merged or retired at a
  /// cell the receipt merged: at a position of the request, a record whose `since` or `until` is
  /// greater than the receipt's number, and anywhere, a record the receipt merged that is no longer
  /// live. Only a later receipt retires a record, so the second finds a cell the receipt's plan
  /// adopted, which is in no request, that a later apply wrote or adopted.
  static boolean touchedInIndex(IndexView view, StoredReceipt applied, Rollbacker.Cells cells) {
    long number = applied.number();
    for (Chunk chunk : cells.chunks()) {
      List<IndexRecord> records = view.records(chunk);
      for (IndexRecord record : records) {
        boolean later = record.since() > number || record.until() > number;
        boolean requested = cells.positions().contains(record.position());
        if ((later && requested) || (record.since() == number && !record.isLive())) {
          return true;
        }
      }
      if (cells.released().contains(chunk.path()) && releasedBesideLater(records, number)) {
        return true;
      }
    }

    return false;
  }

  /// Whether a chunk of the receipt's `release_chunks` holds, at a position where a record has a
  /// `since` or an `until` equal to the receipt's number, a record of a later receipt: a cell the
  /// receipt's release retired a record at, which no request names and a later receipt has since
  /// written, adopted or released.
  private static boolean releasedBesideLater(List<IndexRecord> records, long number) {
    var merged = new LinkedHashSet<Position>();
    for (IndexRecord record : records) {
      if (record.since() == number || record.until() == number) {
        merged.add(record.position());
      }
    }

    for (IndexRecord record : records) {
      if (merged.contains(record.position())
          && (record.since() > number || record.until() > number)) {
        return true;
      }
    }

    return false;
  }
}
