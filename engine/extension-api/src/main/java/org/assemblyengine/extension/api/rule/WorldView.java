package org.assemblyengine.extension.api.rule;

/// What a [Rule] reads of the world the plan leaves. It shows the block of a cell and nothing else:
/// no finding, no owner and no other rule's output.
public interface WorldView {
  /// The block of a cell in the world after the plan: what the plan writes there, else what the
  /// stored snapshot holds. A cell with neither reads as `minecraft:air`. For a finished rule,
  /// reading such an unknown cell also blocks the plan. The view then permits only the cells the
  /// element sets and up to the declared height straight above them.
  ///
  /// @param x the cell's x
  /// @param y the cell's y
  /// @param z the cell's z
  /// @return the block's resource id, such as `minecraft:stone`
  /// @throws IllegalArgumentException when the cell is outside the rule's margin or, for a finished
  ///   rule, outside the permitted columns
  String block(int x, int y, int z);
}
