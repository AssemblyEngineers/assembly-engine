package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Writes the cells of a transaction's units into the batch in flight, and keeps what a failed
/// batch needs to be put back.
///
/// A batch is the cells written since the last confirmed flush. A cell joins the batch with what it
/// held before the game changes it, and its chunk is fenced from saves first, so a write that fails
/// halfway is restored with the rest and no chunk reaches disk holding a write nobody confirmed.
/// The game can also change cells the batch never wrote, such as a neighbor a shape update removes.
/// The ones that end up holding something other than before are the batch's collateral cells, found
/// once, when the batch stops being written.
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
    // The cells the game changed in the reach of the unit being written, in the order it first
    // changed them, each with what it held before the batch. The ones that hold that again once
    // the batch stops being written are not collateral cells.
    final Map<Position, Content> reacted = new LinkedHashMap<>();
    // The collateral cells, found once when the batch stops being written ([#stopWriting]).
    final List<CellChange> collateral = new ArrayList<>();
    // The cells of `changes` the game set again in their own write or changed while the mod wrote
    // a later cell of the batch, and the one the game was writing when it threw, whose `after` is
    // settled when the batch stops being written.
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

  /// How many cells the batch changed, which is what counts as written once its flush is confirmed.
  /// A cell that already held its `write` is not changed and has no journal line. A collateral cell
  /// is not one of the request's cells, so it does not count either.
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
  /// @param reach the chunks the unit's cells can affect, whose cells that the game changes join
  ///   the batch
  /// @return the first cell with an entity that has no safe position to move to, or empty when the
  ///   unit is written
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

  /// The cells of a unit that are to change, which are not the ones that already hold their
  /// `write`, each with what the cell keeps of itself.
  private List<CellChange> changesOf(List<Cell> unit, List<Content> current) {
    var changes = new ArrayList<CellChange>();
    for (int i = 0; i < unit.size(); i++) {
      Cell cell = unit.get(i);
      if (!equality.equal(current.get(i), cell.write())) {
        Content after = equality.carriedForward(current.get(i), cell.write());
        changes.add(new CellChange(cell.at(), current.get(i), after));
      }
    }
    return changes;
  }

  /// Writes air to each cell of a unit that holds a block other than air and goes to a different
  /// block or to air, lowest cell first, before any cell is written its `write`. That way the
  /// halves of a two-cell block are all gone before the halves of another are placed: the game
  /// turns a half to air when the cell next to it holds a half of another block, whichever goes
  /// first. The order is the cells' own, not the order the unit lists them in: clearing the upper
  /// half of a door first makes the game pop the lower half as an item, and a rollback lists a
  /// unit's cells in reverse. A cell whose `write` is air gets it here, and is not written again. A
  /// cell that holds air by its turn, because the game cleared it with the cell before, is left as
  /// it is. The cells join the batch here with their change from what they held to their `write`,
  /// and are settled when the batch stops being written, since a failure between the air and the
  /// `write` leaves them holding neither.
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

  /// Puts a cell's change in the batch in flight, so that a write that fails halfway is restored
  /// with the rest, and fences its chunk before it changes. A cell the game changed earlier in the
  /// batch becomes one the batch changed, with what it held before the batch.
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

  /// The game is about to change another cell while it writes one. A cell in the reach of the unit
  /// (`reach`) joins the batch with what it holds before its first change in the batch, and its
  /// chunk is fenced before it changes. So when the game throws from inside the write later in the
  /// same call, the cells it changed before are fenced and restored with the rest of the batch. A
  /// cell the batch already wrote, the one being written among them, is fenced already, and what it
  /// holds is settled when the batch stops being written, whatever unit's reach it lies in.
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

  /// Finds the collateral cells of the batch in flight, once, when it stops being written: in the
  /// task that wrote it, after its last cell or after a write that failed, the game having thrown
  /// from inside it among them. So what a cell the game changed holds then is what it holds once
  /// the batch's last cell is written, or once the game has thrown. A restoration in a later task,
  /// after its flush failed, takes them as they were found then, and never what someone else
  /// changed since. Each lies in the reach of a unit the batch wrote, which stays retained until
  /// the batch is confirmed or restored. A read that throws finds none, so the restoration that
  /// follows in the same task reads them all again.
  ///
  /// A cell the batch wrote that the game set again in its own write or changed in a later write of
  /// the batch is found the same way, and so is the cell the game was writing when it threw, which
  /// can hold the block of its `write` without the payload. Each can hold neither its `write` nor
  /// what it held before, so the restoration would take it for a cell someone else changed and
  /// leave it. What it holds now stands for what the batch wrote, as it does for a collateral cell,
  /// and nothing else ran in the task to change it.
  ///
  /// So is a cell the batch wrote with a payload, whether or not the game said it changed it. The
  /// game loads a payload through its own code, which drops what it cannot read, such as a stack of
  /// an item that does not exist, and says nothing of it. The cell then holds neither its `write`
  /// nor what it held before, though the batch wrote it and no one else touched it, so restoring
  /// must put it back and not skip it.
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
      if (!equality.equal(reacted.getValue(), now)) {
        found.add(new CellChange(reacted.getKey(), reacted.getValue(), now));
      }
    }

    pending.collateral.addAll(found);
    pending.stopped = true;
  }

  /// Makes the change of each unsettled cell say what the cell holds: when it holds neither its
  /// `write` nor what it held before, the restoration puts it back instead of skipping it. A cell
  /// that holds what it held before is left as the batch's change says, so the restoration leaves
  /// it alone. Settling a cell twice changes nothing, so a read that throws can be tried again.
  private void settleUnitCells() {
    for (int i = 0; i < pending.changes.size(); i++) {
      CellChange change = pending.changes.get(i);
      if (!pending.unsettled.contains(change.at())) {
        continue;
      }
      Content now = game.readCell(request.dimension(), change.at());
      if (!equality.equal(now, change.after()) && !equality.equal(now, change.before())) {
        pending.changes.set(i, new CellChange(change.at(), change.before(), now));
      }
    }
  }

  /// Begins an empty batch, leaving the one before it with whoever took its [#fenced] chunks.
  void startNext() {
    pending = new Batch();
  }
}
