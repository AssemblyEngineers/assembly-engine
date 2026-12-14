package org.assemblyengine.engine.render.raster;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Position;

/// The box a view frames, from `min` to `max` inclusive. For `top` and `iso` it is the smallest box
/// that holds every cell of a plan, its `write` and `clear` cells, its `confirm` cells and its
/// `conflict` cells alike, and a plan without cells has none, so those views fail. For a declared
/// view it is the view's box.
///
/// @param min the least x, y and z of the box
/// @param max the greatest x, y and z of the box
public record Frame(Position min, Position max) {
  /// The frame of the cells of a plan's units, of its confirm cells and of its conflict cells, or
  /// nothing when the plan has no cell.
  public static Optional<Frame> of(
      List<List<Cell>> units, List<PlanReading.Confirm> confirms, List<Position> conflicts) {
    var bounds = new Bounds();
    for (List<Cell> unit : units) {
      for (Cell cell : unit) {
        bounds.include(cell.at());
      }
    }

    for (PlanReading.Confirm confirm : confirms) {
      bounds.include(confirm.at());
    }

    for (Position conflict : conflicts) {
      bounds.include(conflict);
    }

    return bounds.frame();
  }

  /// The least and greatest coordinates of the cells seen so far, kept without holding the cells,
  /// since a plan may have millions.
  private static final class Bounds {
    private long minX = Long.MAX_VALUE;
    private long minY = Long.MAX_VALUE;
    private long minZ = Long.MAX_VALUE;
    private long maxX = Long.MIN_VALUE;
    private long maxY = Long.MIN_VALUE;
    private long maxZ = Long.MIN_VALUE;
    private boolean any;

    /// Widens the bounds to hold a cell.
    void include(Position at) {
      any = true;
      minX = Math.min(minX, at.x());
      minY = Math.min(minY, at.y());
      minZ = Math.min(minZ, at.z());

      maxX = Math.max(maxX, at.x());
      maxY = Math.max(maxY, at.y());
      maxZ = Math.max(maxZ, at.z());
    }

    /// The frame of the cells seen, or nothing when none was.
    Optional<Frame> frame() {
      if (!any) {
        return Optional.empty();
      }

      return Optional.of(new Frame(new Position(minX, minY, minZ), new Position(maxX, maxY, maxZ)));
    }
  }
}
