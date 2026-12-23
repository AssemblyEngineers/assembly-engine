package org.assemblyengine.engine.editor;

import java.util.Map;
import java.util.function.Supplier;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Captured data from which a design can be reconstructed without loading extensions.
public interface DesignRecipe extends Supplier<DesignCells> {
  /// Creates a lazy design backed by this recipe.
  default LazyDesign design() {
    return new LazyDesign(this);
  }

  /// Gives the states a plan would give the cells of a cross-section that stands on an endless
  /// straight level path running east, so that the cells before and after a cell along the path
  /// hold what it holds and every other cell is air. The registry dump and the block pack families
  /// are those the design was captured with, and nothing of its stored world is read.
  ///
  /// @param section the block of each set cell, by its position across the path, with `x` of 0
  /// @return the state of each set cell, at the same positions. A block the dump does not list, or
  ///   with a property or value the dump does not give it, is returned as given.
  Map<Position, BlockState> endless(Map<Position, BlockState> section);
}
