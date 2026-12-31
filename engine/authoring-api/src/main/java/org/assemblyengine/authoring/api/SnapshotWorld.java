package org.assemblyengine.authoring.api;

import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;

/// Read-only access to the stored snapshot selected for a solve. Every coordinate is an absolute
/// block coordinate. Uncaptured cells are unknown, even within the assembly's bounds.
///
/// The engine tracks [#blockState(int, int, int)], [#hasBlockEntity(int, int, int)] and
/// [#biome(int, int, int)] separately. Each query records the value it exposes or the absence
/// observed when it throws. A saved solution becomes stale if that observation changes.
public interface SnapshotWorld extends WorldView {
  /// Reads only the block ID. For compatibility, the engine leaves this query untracked. A saved
  /// solution can remain current when the block changes. If the solution depends on this cell, read
  /// the ID with `block()` on the state returned by [#blockState(int, int, int)].
  ///
  /// @param x the east-west coordinate
  /// @param y the height coordinate
  /// @param z the north-south coordinate
  /// @return the captured block's resource ID, including `minecraft:air` for known air
  /// @throws IllegalStateException when no cell was captured at the position
  @Override
  String block(int x, int y, int z);

  /// Reads the exact observed state, including every property stored for the cell. The engine
  /// records the whole state even if the solver uses only the block ID.
  ///
  /// @param x the east-west coordinate
  /// @param y the height coordinate
  /// @param z the north-south coordinate
  /// @return the captured block ID and property values, with no defaults added
  /// @throws IllegalStateException when no cell was captured at the position
  BlockState blockState(int x, int y, int z);

  /// Tests for a block entity. The engine records presence only, so a change to the payload alone
  /// leaves this observation current.
  ///
  /// @param x the east-west coordinate
  /// @param y the height coordinate
  /// @param z the north-south coordinate
  /// @return true if the captured cell holds a block entity
  /// @throws IllegalStateException when no cell was captured at the position
  boolean hasBlockEntity(int x, int y, int z);

  /// Reads the biome of the 4 by 4 by 4 biome cell containing the given block position.
  ///
  /// @param x the east-west block coordinate
  /// @param y the height in block coordinates
  /// @param z the north-south block coordinate
  /// @return the captured biome's resource ID
  /// @throws IllegalStateException when no biome was captured at the position, even if the block
  ///   state is known
  String biome(int x, int y, int z);
}
