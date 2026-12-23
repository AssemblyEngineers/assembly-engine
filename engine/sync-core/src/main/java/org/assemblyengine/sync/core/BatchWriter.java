package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Writes transaction units and keeps the before and after contents needed to restore the current
/// batch.
///
/// Record the original contents and fence each affected chunk before the game changes it. This lets
/// the caller restore a partial write in memory and keeps the chunk off disk until the batch's
/// journal flush is confirmed or the batch is restored. The batch also records cells within reach
/// that the game changes during a write, such as a neighbor removed by a shape update. A collateral
/// entry is needed only if the cell still differs at the end of the write task.
///
/// Every method runs on the game's server thread.
final class BatchWriter {
  private final Transactions owner;
  private final GameAccess game;
  private final TransactionRequest request;
  private final Equality equality;
  private Batch pending = new Batch();

  /// The cells written since the last confirmed flush: the batch in flight.
  private static final class Batch {
    final List<CellChange> changes = new ArrayList<>();
    final Set<Position> changed = new LinkedHashSet<>();
    // Original contents of possible collateral cells, in first-change order. Restoration uses
    // that order to put a dependent block back after its support.
    final Map<Position, Content> reacted = new LinkedHashMap<>();
    // Collateral changes captured at the end of the write task.
    final List<CellChange> collateral = new ArrayList<>();
    // Direct writes whose final contents must be read back for restoration.
    final Set<Position> unsettled = new LinkedHashSet<>();
    final Set<ChunkPos> fenced = new LinkedHashSet<>();
    long cells;
    // The cell the game is writing: set before the write, cleared when it returns, so a write that
    // throws leaves it set.
    @org.jspecify.annotations.Nullable Position writing;
    boolean stopped;
  }

  /// Prepares an empty batch for the transaction of the request.
  ///
  /// @param equality how the request's masks compare two contents
  BatchWriter(Transactions owner, TransactionRequest request, Equality equality) {
    this.owner = owner;
    this.game = owner.game;
    this.request = request;
    this.equality = equality;
  }

  /// How many cells the units written into the batch name, whether or not each one changed.
  long cells() {
    return pending.cells;
  }

  /// Counts the direct changes in the batch. Cells that already matched their `write` and
  /// collateral changes are excluded. This count contributes to `written` after confirmation.
  int changeCount() {
    return pending.changes.size();
  }

  /// The chunks the batch fenced from saves, which are released once the batch is confirmed or
  /// restored.
  Set<ChunkPos> fenced() {
    return pending.fenced;
  }

  /// Writes the cells of one unit whole, given what they hold now, and moves the entities out of
  /// the cells that became solid.
  ///
  /// @param reach the chunks in which a reaction to this unit's writes can count as collateral
  /// @return the first cell with an entity that could not be moved to safety, or empty if none
  Optional<Position> writeUnit(List<Cell> unit, List<Content> current, Set<ChunkPos> reach) {
    List<CellChange> changes = changesOf(unit, current);
    Set<Position> cleared = unit.size() > 1 ? clearThroughAir(changes, reach) : Set.of();

    for (CellChange change : changes) {
      if (!cleared.contains(change.at())) {
        join(change);
      } else if (change.after().equals(CellChange.AIR)) {
        // The air step wrote it already, and that was its `write`.
        continue;
      }
      write(change.at(), change.after(), reach);
    }

    pending.cells += unit.size();

    return relocate(changes);
  }

  /// Records changes only where the cell needs a write. When the block stays the same, carry
  /// forward existing game-owned properties and, when both payloads exist, masked fields.
  private List<CellChange> changesOf(List<Cell> unit, List<Content> current) {
    var changes = new ArrayList<CellChange>();
    for (int i = 0; i < unit.size(); i++) {
      Cell cell = unit.get(i);
      if (equality.needsWrite(current.get(i), cell.write())) {
        Content after = equality.carriedForward(current.get(i), cell.write());
        changes.add(new CellChange(cell.at(), current.get(i), after));
      }
    }
    return changes;
  }

  /// Clears blocks that the unit replaces or removes before placing any new blocks. For example,
  /// the game would remove a new door half placed next to an old half of another block. Clear from
  /// the bottom up, even when rollback lists the upper half first, because clearing it first can
  /// make the lower half drop as an item.
  ///
  /// A shape update may already have cleared a cell by its turn. Record it either way, since a
  /// failure during this pass can leave air where the unit meant to place a block.
  ///
  /// @return the cells that joined the batch
  private Set<Position> clearThroughAir(List<CellChange> changes, Set<ChunkPos> reach) {
    var cleared = new LinkedHashSet<Position>();
    var replaced = new ArrayList<CellChange>();
    for (CellChange change : changes) {
      if (change.leavesItsBlock()) {
        replaced.add(change);
      }
    }
    replaced.sort(Comparator.comparing(CellChange::at, Restorer.BY_Y_THEN_Z_THEN_X));

    for (CellChange change : replaced) {
      join(change);
      pending.unsettled.add(change.at());
      cleared.add(change.at());
      if (!CellChange.isAir(game.readCell(request.dimension(), change.at()))) {
        write(change.at(), CellChange.AIR, reach);
      }
    }
    return cleared;
  }

  /// Records a direct change before writing it. If the game already changed the cell in this batch,
  /// use its contents before that first change for restoration.
  private void join(CellChange change) {
    Content reacted = pending.reacted.remove(change.at());
    pending.changes.add(
        reacted == null ? change : new CellChange(change.at(), reacted, change.after()));
    pending.changed.add(change.at());
    fence(Chunks.of(change.at()));
  }

  /// Writes a cell of the batch, which has joined it.
  private void write(Position at, Content content, Set<ChunkPos> reach) {
    pending.writing = at;
    game.writeCell(
        request.dimension(),
        at,
        content,
        owner.drops,
        (other, held) -> reacting(other, held, reach));
    pending.writing = null;
  }

  /// Records a reaction before it happens, so a later exception in the same write leaves enough
  /// information to restore the cell. Reach limits new collateral candidates. A reaction to any
  /// direct write in the batch calls for a readback, even outside the current unit's reach.
  private void reacting(Position other, Content held, Set<ChunkPos> reach) {
    if (pending.changed.contains(other)) {
      pending.unsettled.add(other);
      return;
    }
    ChunkPos chunk = Chunks.of(other);
    if (!reach.contains(chunk)) {
      return;
    }
    pending.reacted.putIfAbsent(other, held);
    fence(chunk);
  }

  /// Keeps a chunk the batch changed off disk until the batch's flush is confirmed or the batch is
  /// restored.
  private void fence(ChunkPos chunk) {
    if (pending.fenced.add(chunk)) {
      owner.fence.hold(request.dimension(), List.of(chunk));
    }
  }

  /// Moves the entities out of the cells that became solid. Returns the first cell with an entity
  /// that has nowhere to go, or empty when every entity moved.
  private Optional<Position> relocate(List<CellChange> changes) {
    var cells = new ArrayList<Position>();
    for (CellChange change : changes) {
      cells.add(change.at());
    }
    return game.relocateEntities(request.dimension(), cells);
  }

  /// The batch in flight as its journal line holds it: the cells its units changed, and its
  /// collateral cells, which the game changed and left holding something other than before.
  JournalLines.BatchLine line() {
    stopWriting();
    return new JournalLines.BatchLine(pending.changes, pending.collateral);
  }

  /// Captures final contents in the write task, after the last write or an exception. The affected
  /// chunks are still retained. A later restoration after a failed flush reuses this snapshot so
  /// that intervening edits can be recognized and skipped.
  ///
  /// Read back direct writes affected by reactions, partial writes or payload loading. A write can
  /// fail after setting the block but before loading its payload. The game can also silently
  /// discard payload data, such as a stack of an unknown item.
  ///
  /// Record the collateral list only after every read succeeds. If sealing the batch fails while
  /// reading it, restoration can retry those reads in the same task.
  private void stopWriting() {
    if (pending.stopped) {
      return;
    }

    if (pending.writing != null) {
      pending.unsettled.add(pending.writing);
      pending.writing = null;
    }
    for (CellChange change : pending.changes) {
      if (change.after().optionalPayload().isPresent()) {
        pending.unsettled.add(change.at());
      }
    }
    if (!pending.unsettled.isEmpty()) {
      settleUnitCells();
    }

    var found = new ArrayList<CellChange>();
    for (Map.Entry<Position, Content> reacted : pending.reacted.entrySet()) {
      Content now = game.readCell(request.dimension(), reacted.getKey());
      // A predicted property counts, since no unit gives a cell beside the request its value back.
      if (equality.needsWrite(now, reacted.getValue())) {
        found.add(new CellChange(reacted.getKey(), reacted.getValue(), now));
      }
    }

    pending.collateral.addAll(found);
    pending.stopped = true;
  }

  /// Record an observed result that matches neither `before` nor `after` under the request's masks
  /// so restoration recognizes it as this batch's write. Keep the recorded change when the cell
  /// already matches `before`. Readback can be retried in the same task if a read throws.
  private void settleUnitCells() {
    for (int i = 0; i < pending.changes.size(); i++) {
      CellChange change = pending.changes.get(i);
      if (!pending.unsettled.contains(change.at())) {
        continue;
      }
      Content now = game.readCell(request.dimension(), change.at());
      if (!equality.matches(now, change.after()) && !equality.matches(now, change.before())) {
        pending.changes.set(i, new CellChange(change.at(), change.before(), now));
      }
    }
  }

  /// Begins an empty batch, leaving the one before it with whoever took its [#fenced] chunks.
  void startNext() {
    pending = new Batch();
  }
}
