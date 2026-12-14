package org.assemblyengine.engine.plan.cells;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.FloatingComponents;

/// What a rule reads of the world the plan leaves: the block of each cell within the rule's margin
/// of the cells its element sets, and nothing else. A cell past the margin throws, so a rule cannot
/// learn of the world beyond the halo it declared, and the view holds no finding, owner or other
/// rule's output.
final class RuleView implements WorldView {
  /// The block a cell reads as when the world after the plan gives it no content.
  static final String AIR = "minecraft:air";

  // Stands in for the bounds of a footprint of no cells, where the search finds no cell to be near.
  private static final Box NO_BOUNDS = new Box(new Position(0, 0, 0), new Position(0, 0, 0));

  private final FloatingComponents.World world;
  private final Set<Position> footprint;
  private final int margin;
  private final Box bounds;

  /// Whether each cell asked about is within the margin, so a rule that reads a cell again does not
  /// repeat the search.
  private final Map<Position, Boolean> within = new LinkedHashMap<>();

  /// A view of the world within `margin` face steps of the cells in `footprint`.
  RuleView(FloatingComponents.World world, Set<Position> footprint, int margin) {
    this.world = world;
    this.footprint = footprint;
    this.margin = margin;
    this.bounds = Boxes.around(footprint).orElse(NO_BOUNDS);
  }

  /// The block of the cell once the plan is written, or `minecraft:air` when the world gives the
  /// cell no content.
  ///
  /// @throws IllegalArgumentException when no cell the element sets is within the margin of the
  ///   cell
  @Override
  public String block(int x, int y, int z) {
    var at = new Position(x, y, z);
    if (!within.computeIfAbsent(at, this::near)) {
      throw new IllegalArgumentException(
          "the cell ["
              + x
              + ", "
              + y
              + ", "
              + z
              + "] is past the margin of "
              + margin
              + " from the cells of the element");
    }

    return world.at(at).map(Content::block).orElse(AIR);
  }

  /// Whether a cell is at most `margin` face steps from a cell of the footprint. The cells of the
  /// footprint's bounds grown by the margin are the only ones to search.
  private boolean near(Position at) {
    if (at.x() < bounds.min().x() - margin
        || at.x() > bounds.max().x() + margin
        || at.y() < bounds.min().y() - margin
        || at.y() > bounds.max().y() + margin
        || at.z() < bounds.min().z() - margin
        || at.z() > bounds.max().z() + margin) {
      return false;
    }

    for (int dx = -margin; dx <= margin; dx++) {
      int restX = margin - Math.abs(dx);
      for (int dy = -restX; dy <= restX; dy++) {
        int restY = restX - Math.abs(dy);
        for (int dz = -restY; dz <= restY; dz++) {
          if (footprint.contains(Coordinates.offset(at, dx, dy, dz))) {
            return true;
          }
        }
      }
    }

    return false;
  }
}
