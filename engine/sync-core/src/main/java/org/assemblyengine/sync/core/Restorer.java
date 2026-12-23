package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.sync.core.JournalLines.BatchLine;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Puts back what a transaction wrote, one batch at a time, newest batch first.
///
/// A cell that still holds what the transaction wrote gets the content it held before. A cell that
/// holds what it held before is left alone, because a crash can stop a restoration or leave a write
/// that never reached disk. Any other cell was changed by someone else since, so it is skipped and
/// reported, never overwritten. Restoring a batch twice therefore does no harm. A collateral cell
/// is put back the same way, with what the game left in it as what the transaction wrote, except
/// one the game has worked out again since.
///
/// A cell of a unit of more than one cell that went from one block to another is put back through
/// air, as it was written: put back one at a time, a restored half would turn to air beside the
/// half of the block that replaced it, and the half beside it with it.
///
/// Every method MUST run on the game's server thread.
final class Restorer {
  /// The order of the cells a restoration skipped and of the cells a cleanup found differing.
  static final Comparator<Position> BY_Y_THEN_Z_THEN_X =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private final GameAccess game;
  private final Equality equality;
  private final String dimension;
  // The cells of the request's units of more than one cell. A batch line lists its changes without
  // the units they were written in, so the request says which cells went together.
  private final Set<Position> ofManyCells;
  private final Set<Position> skipped = new TreeSet<>(BY_Y_THEN_Z_THEN_X);

  /// Prepares the restoration of what the transaction of the request wrote.
  Restorer(GameAccess game, TransactionRequest request) {
    this.game = game;
    this.equality = new Equality(request.masks());
    this.dimension = request.dimension();
    this.ofManyCells = new LinkedHashSet<>();
    for (List<Cell> unit : request.units()) {
      if (unit.size() > 1) {
        for (Cell cell : unit) {
          ofManyCells.add(cell.at());
        }
      }
    }
  }

  /// Restores one batch: the cells its units changed, the last first, then its collateral cells in
  /// the order the game first changed them. So a support goes back before the block the game
  /// removed when the support went, and a block the game removed before another goes back first.
  /// Restoration cannot be refused, so it keeps each chunk it touches loaded, and a chunk the game
  /// cannot load stops it with a fault.
  void restore(BatchLine batch) {
    var retained = new ArrayList<ChunkPos>();
    try {
      for (ChunkPos chunk : chunksOf(batch)) {
        game.retain(dimension, chunk);
        retained.add(chunk);
      }

      List<CellChange> changes = batch.changes();
      Set<Position> cleared = clearThroughAir(changes);
      for (int i = changes.size() - 1; i >= 0; i--) {
        CellChange change = changes.get(i);
        if (cleared.contains(change.at())) {
          put(change);
        } else {
          restoreCell(change);
        }
      }

      for (CellChange collateral : batch.collateral()) {
        if (!workedOutAgain(collateral)) {
          restoreCell(collateral);
        }
      }
    } finally {
      for (ChunkPos chunk : retained) {
        game.release(dimension, chunk);
      }
    }
  }

  /// Writes air to each cell of a unit of more than one cell that the batch took from a block other
  /// than air to another block or to air and that still holds what the transaction wrote, before
  /// any cell is put back, lowest cell first. The cells are chosen before the first air is written,
  /// since the game clears one half of a block as the other goes, and a cell that holds air by its
  /// turn is left as it is.
  ///
  /// @return the cells that were cleared, which are put back without a check of what they hold
  private Set<Position> clearThroughAir(List<CellChange> changes) {
    var cleared = new TreeSet<Position>(BY_Y_THEN_Z_THEN_X);
    for (int i = changes.size() - 1; i >= 0; i--) {
      CellChange change = changes.get(i);
      if (ofManyCells.contains(change.at())
          && change.leavesItsBlock()
          && equality.matches(game.readCell(dimension, change.at()), change.after())) {
        cleared.add(change.at());
      }
    }

    for (Position at : cleared) {
      if (!CellChange.isAir(game.readCell(dimension, at))) {
        game.writeCell(dimension, at, CellChange.AIR, ItemDrops.SUPPRESS, (other, held) -> {});
      }
    }
    return cleared;
  }

  /// Whether the game has worked a collateral cell out again since the batch. That can only be told
  /// where the batch changed predicted properties alone: [Equality#matches] ignores them, so the
  /// cell would still pass for untouched, and putting it back would write an old post or shape over
  /// the one its neighbors now call for.
  private boolean workedOutAgain(CellChange collateral) {
    if (!equality.matches(collateral.before(), collateral.after())) {
      return false;
    }

    var current = game.readCell(dimension, collateral.at());
    return equality.matches(current, collateral.after())
        && equality.needsWrite(current, collateral.after());
  }

  /// Puts one cell back, or skips it when someone else changed it. What the game changes in turn is
  /// the world reacting to the restoration, which nothing restores.
  private void restoreCell(CellChange change) {
    var current = game.readCell(dimension, change.at());
    if (equality.matches(current, change.after())) {
      put(change);
    } else if (!equality.matches(current, change.before())) {
      skipped.add(change.at());
    }
  }

  /// Writes what the cell held before the change. Restoring never lets a block drop items: the
  /// items are the cells' to give back, not the world's to gain.
  private void put(CellChange change) {
    game.writeCell(
        dimension, change.at(), change.before(), ItemDrops.SUPPRESS, (other, held) -> {});
  }

  /// The chunks a batch's cells lie in, its collateral cells' among them, each once.
  private static Set<ChunkPos> chunksOf(BatchLine batch) {
    var chunks = new LinkedHashSet<ChunkPos>();
    for (CellChange change : batch.changes()) {
      chunks.add(Chunks.of(change.at()));
    }
    for (CellChange change : batch.collateral()) {
      chunks.add(Chunks.of(change.at()));
    }
    return chunks;
  }

  /// The cells restoration skipped because someone else changed them, ascending by y, then z, then
  /// x.
  List<Position> skipped() {
    return List.copyOf(skipped);
  }
}
