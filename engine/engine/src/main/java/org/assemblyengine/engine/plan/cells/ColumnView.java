package org.assemblyengine.engine.plan.cells;

import java.util.Comparator;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.FloatingComponents;

/// The nearest starting cell at or below the query suffices, even with several in one column.
final class ColumnView implements WorldView {
  private final NavigableSet<Position> starts =
      new TreeSet<>(
          Comparator.comparingLong(Position::x)
              .thenComparingLong(Position::z)
              .thenComparingLong(Position::y));
  private final Set<Position> unknown = new TreeSet<>();
  private final FloatingComponents.World world;
  private final int height;

  ColumnView(FloatingComponents.World world, Set<Position> footprint, int height) {
    this.world = world;
    this.height = height;
    starts.addAll(footprint);
  }

  @Override
  public String block(int x, int y, int z) {
    var at = new Position(x, y, z);
    var below = starts.floor(at);
    if (below == null || below.x() != x || below.z() != z || below.y() < (long) y - height) {
      throw new IllegalArgumentException("the cell " + at + " is outside the rule's columns");
    }
    var content = world.at(at);
    if (content.isPresent()) return content.orElseThrow().block();
    unknown.add(at);
    return RuleView.AIR;
  }

  /// A rule cannot turn missing snapshot content into an approval by ignoring the fallback.
  Set<Position> unknown() {
    return unknown;
  }
}
