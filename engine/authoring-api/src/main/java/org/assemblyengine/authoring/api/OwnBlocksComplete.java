package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// A complete answer, including a proved empty one.
///
/// @param positions the target's writes in y, z, x order, once each
/// @since 0.2.21
public record OwnBlocksComplete(List<Position> positions) implements OwnBlocks {
  /// Keeps an immutable copy of the positions.
  public OwnBlocksComplete {
    positions = List.copyOf(positions);
  }
}
