package org.assemblyengine.world.physics;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.extension.api.space.Position;

/// What a read down a column found: ground at a cell, or the reason it found none. Either way it
/// has the cells the read read. The reasons are the world's, and the engine gives each the cause of
/// its finding.
public sealed interface GroundScan {
  /// The cells the read read.
  GroundRead read();

  /// Why a read found no ground.
  enum Reason {
    /// The column has no cell left to read below the snapshot's lowest y.
    NO_GROUND,
    /// The read reached a cell it takes no content for.
    UNKNOWN_GROUND
  }

  /// The read found ground at a cell.
  ///
  /// @param ground the ground cell
  /// @param read the cells the read read
  record Found(Position ground, GroundRead read) implements GroundScan {}

  /// The read found no ground.
  ///
  /// @param reason why it found none
  /// @param read the cells the read read
  record Missing(Reason reason, GroundRead read) implements GroundScan {}

  /// Whether a cell of the block is ground for a read that passes the blocks.
  static boolean ground(List<String> passes, String block) {
    return !block.equals("minecraft:air") && !passes.contains(block);
  }

  /// The first ground cell below a cell, read down its column.
  ///
  /// @param minY the lowest y of the stored snapshot, below which the column has no cell to read
  /// @param content the block a read takes for a cell, empty when it takes no content
  static GroundScan below(
      Position start,
      List<String> passes,
      long minY,
      Function<Position, Optional<String>> content) {
    var read = new ArrayList<Position>();
    for (long y = start.y(); ; y--) {
      if (y <= minY) {
        // The next cell lies below the snapshot's lowest y, whatever the read would take for it.
        if (y != Long.MIN_VALUE) {
          read.add(new Position(start.x(), y - 1, start.z()));
        }
        return new Missing(Reason.NO_GROUND, new GroundRead(passes, read));
      }

      var at = new Position(start.x(), y - 1, start.z());
      read.add(at);
      Optional<String> block = content.apply(at);
      if (block.isEmpty()) {
        return new Missing(Reason.UNKNOWN_GROUND, new GroundRead(passes, read));
      }

      if (ground(passes, block.get())) {
        return new Found(at, new GroundRead(passes, read));
      }
    }
  }
}
