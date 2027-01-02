package org.assemblyengine.engine.plan.core;

import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;

/// The candidate filter must cover each direct dependency used by the plan reader and apply.
public final class DirectSupport {
  public static final int REACH = 1;

  private DirectSupport() {}

  /// The supporting cell for the selected registry rule.
  public static Position at(Position cell, Registry.Direction direction) {
    return new Position(
        cell.x() + direction.dx(), cell.y() + direction.dy(), cell.z() + direction.dz());
  }

  /// Gravity uses the same one-cell step.
  public static Position below(Position cell) {
    return at(cell, Registry.Direction.DOWN);
  }
}
