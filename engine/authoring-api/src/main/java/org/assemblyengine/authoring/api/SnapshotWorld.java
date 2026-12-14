package org.assemblyengine.authoring.api;

import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;

/// The read-only cells of the stored snapshot selected for a solve.
public interface SnapshotWorld extends WorldView {
  /// The resource id of a known cell, including known air.
  ///
  /// @throws IllegalStateException when the cell is unknown
  @Override
  String block(int x, int y, int z);

  /// The complete block state of a known cell, with exactly its stored properties.
  ///
  /// @throws IllegalStateException when the cell is unknown
  BlockState blockState(int x, int y, int z);

  /// Whether a known cell holds a block entity, without exposing its payload.
  ///
  /// @throws IllegalStateException when the cell is unknown
  boolean hasBlockEntity(int x, int y, int z);

  /// The stored biome id of the 4 by 4 by 4 biome cell containing this block position.
  ///
  /// @throws IllegalStateException when the selected snapshot gives no biome at the position
  String biome(int x, int y, int z);
}
