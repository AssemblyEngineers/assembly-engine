package org.assemblyengine.engine.render.raster;

/// Walks a rectangular grid from a fixed eye. The cursor is reused for every ray of a draw, and its
/// cell is valid after a successful [#start] or [#advance].
final class CellTraversal {
  private final Axis x;
  private final Axis y;
  private final Axis z;

  CellTraversal(Pose.Vec eye, int sizeX, int sizeY, int sizeZ) {
    x = new Axis(eye.x(), sizeX);
    y = new Axis(eye.y(), sizeY);
    z = new Axis(eye.z(), sizeZ);
  }

  /// A bound on visits for scratch storage. Each step moves one cell on one axis, and no axis
  /// reverses, even when the ray steps through several cells at the same distance.
  int cellBudget() {
    return x.size + y.size + z.size + 3;
  }

  /// Enters the first cell if the forward ray intersects all three closed slabs at once.
  boolean start(double dx, double dy, double dz) {
    double near = Math.max(0, Math.max(x.entry(dx), Math.max(y.entry(dy), z.entry(dz))));
    double far = Math.min(x.exit(dx), Math.min(y.exit(dy), z.exit(dz)));
    if (x.size == 0 || y.size == 0 || z.size == 0 || near > far) {
      return false;
    }

    x.start(dx, near);
    y.start(dy, near);
    z.start(dz, near);
    return true;
  }

  /// Steps across the nearest plane, stopping at the first step outside the grid. Ties prefer Z,
  /// then Y, then X. Cells touched only at that edge or corner can still have a visible face.
  boolean advance() {
    if (x.next < y.next && x.next < z.next) {
      return x.advance();
    }
    if (y.next < z.next) {
      return y.advance();
    }
    return z.advance();
  }

  /// The cell's index in the scene's X, then Z, then Y storage order.
  int index() {
    return (y.cell * z.size + z.cell) * x.size + x.cell;
  }

  int x() {
    return x.cell;
  }

  int y() {
    return y.cell;
  }

  int z() {
    return z.cell;
  }

  /// The fixed slab and incremental plane crossings along one axis.
  private static final class Axis {
    private final double eye;
    private final int size;
    private int cell;
    private int step;
    private double next;
    private double interval;

    Axis(double eye, int size) {
      this.eye = eye;
      this.size = size;
    }

    /// Parallel rays are already in the slab at every parameter, or never enter it.
    double entry(double direction) {
      if (direction == 0) {
        return eye >= 0 && eye <= size ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
      }
      return Math.min(-eye / direction, (size - eye) / direction);
    }

    /// The far end of the same interval, so a parallel miss has its exit before its entry.
    double exit(double direction) {
      if (direction == 0) {
        return eye >= 0 && eye <= size ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
      }
      return Math.max(-eye / direction, (size - eye) / direction);
    }

    /// Measures the first plane crossing from the eye and the interval between later crossings.
    void start(double direction, double near) {
      // Include the boundary cell when entry is on a wall, even if rounding puts it outside.
      cell = Math.min(Math.max((int) Math.floor(eye + direction * near), 0), size - 1);
      step = direction > 0 ? 1 : -1;
      if (direction == 0) {
        next = Double.POSITIVE_INFINITY;
        interval = Double.POSITIVE_INFINITY;
      } else {
        next = ((step > 0 ? cell + 1 : cell) - eye) / direction;
        interval = Math.abs(1 / direction);
      }
    }

    boolean advance() {
      cell += step;
      next += interval;
      return cell >= 0 && cell < size;
    }
  }
}
