package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Position;

/// A question the engine could not answer in full.
///
/// @param reason what prevented the judgment
/// @param cell one affected position when known
/// @since 0.2.21
public record OwnBlocksUnavailable(OwnBlocksReason reason, Optional<Position> cell)
    implements OwnBlocks {
  /// Requires a reason and an explicit choice of whether a cell is known.
  public OwnBlocksUnavailable {
    Objects.requireNonNull(reason);
    Objects.requireNonNull(cell);
  }
}
