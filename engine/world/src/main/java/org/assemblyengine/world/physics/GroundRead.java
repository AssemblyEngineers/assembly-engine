package org.assemblyengine.world.physics;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// The cells one ground read read, in the order it read them, and the blocks it passes.
///
/// @param passes the blocks the read passes rather than takes for ground
/// @param cells the cells the read read, from the top down
public record GroundRead(List<String> passes, List<Position> cells) {
  /// Copies the blocks and the cells.
  public GroundRead {
    passes = List.copyOf(passes);
    cells = List.copyOf(cells);
  }
}
