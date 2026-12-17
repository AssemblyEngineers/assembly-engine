package org.assemblyengine.sync.core;

import java.util.Map;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;

/// A cell that changed. A batch's journal line holds one for each cell the batch's units changed
/// and one for each of its collateral cells, the cells the game changed while it wrote a cell of
/// the batch ([org.assemblyengine.sync.core.game.GameAccess#writeCell]).
///
/// @param at the cell
/// @param before what the cell held before the change
/// @param after what the cell holds after it
record CellChange(Position at, Content before, Content after) {
  /// What a cell of a unit that replaces one block with another is cleared to first, writing it and
  /// restoring it.
  static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  /// Whether a content is the block `minecraft:air`.
  static boolean isAir(Content content) {
    return content.block().equals(AIR.block());
  }

  /// Whether the change takes a block other than air away from the cell, to a different block or to
  /// air. In a unit of more than one cell such a cell is cleared to air before any cell is written
  /// its `write`.
  boolean leavesItsBlock() {
    return !isAir(before) && !before.block().equals(after.block());
  }
}
