package org.assemblyengine.sync.core;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Info;

/// Finds a server dimension by identifier in the order the game reports it.
final class DimensionLookup {
  private DimensionLookup() {}

  static Optional<Info.Dimension> find(GameAccess game, String id) {
    List<Info.Dimension> dimensions = game.onServerThread(game::dimensions);
    return dimensions.stream().filter(dimension -> dimension.id().equals(id)).findFirst();
  }
}
