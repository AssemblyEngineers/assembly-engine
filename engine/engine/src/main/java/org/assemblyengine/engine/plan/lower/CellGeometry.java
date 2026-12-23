package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.world.physics.GroundScan;

/// Works out which cells a form reaches: the cells of a sweep's segments, where its sections and
/// slots land, the seam cells past its ends, the cell one step from a terminal, the cause of a
/// ground read that found no ground and where a stamp's offset turns to.
///
/// Every coordinate is worked out exactly, since two anchors a `long` can hold may have a segment
/// between them, or a section move a cell, past what a `long` holds. Such a cell lies outside the
/// bounds, which is all a lowering needs to know of it.
///
/// @param bounds the box of the site; a cell outside it is never given
record CellGeometry(Box bounds) {
  static final String AIR = "minecraft:air";

  /// The longest segment of a sweep whose cells are worked out in `long` arithmetic, where `2 * i *
  /// d` cannot overflow.
  private static final long SHORT_SEGMENT = 1L << 30;

  /// Lowest first, by the class of a part's role and then by its tag.
  static final Comparator<Part> PART_RANK =
      Comparator.comparing((Part p) -> p.role().spatialClass())
          .thenComparing(Part::tag, CodePointOrder.INSTANCE);

  /// A point of a slot: a cell of its sweep's path moved by the slot, and the quarter turns that
  /// take east to the way the cell's segment faces.
  record SlotPoint(Position at, int turns) {}

  /// The points of one slot in the order of their indices, none when a cell of the path, moved by
  /// the slot, lies outside the bounds or at a coordinate a `long` cannot hold.
  record SlotPoints(boolean outside, List<SlotPoint> points) {}

  /// The seam cells of a sweep inside the bounds, and whether one lies outside them.
  record Seams(SortedSet<Position> cells, boolean outside) {}

  /// The two anchors that bound one segment.
  private record Segment(Position from, Position to) {}

  /// The direction and offsets that move a cell beside a segment.
  private record Movement(long rightX, long rightZ, long across, long up) {}

  /// Exact coordinates before the result is checked against the bounds.
  private record ExactPoint(BigInteger x, BigInteger y, BigInteger z) {}

  /// The cause an element gets when a read down a column found no ground.
  static Cause cause(GroundScan.Reason reason) {
    return switch (reason) {
      case NO_GROUND -> Cause.NO_GROUND;
      case UNKNOWN_GROUND -> Cause.UNKNOWN_GROUND;
    };
  }

  /// The cell one step from a cell toward a side, or none when a `long` cannot hold it.
  static Optional<Position> beyond(Position at, Side facing) {
    long dx = 0;
    long dy = 0;
    long dz = 0;
    switch (facing) {
      case DOWN -> dy = -1;
      case UP -> dy = 1;
      case NORTH -> dz = -1;
      case SOUTH -> dz = 1;
      case WEST -> dx = -1;
      case EAST -> dx = 1;
    }

    return exact(
        BigInteger.valueOf(at.x()).add(BigInteger.valueOf(dx)),
        BigInteger.valueOf(at.y()).add(BigInteger.valueOf(dy)),
        BigInteger.valueOf(at.z()).add(BigInteger.valueOf(dz)));
  }

  /// Whether a cell is one that a profile laid along a path reaches, wherever the bounds lie. It is
  /// worked out for the one cell, so a path that runs far outside the bounds costs no more than a
  /// short one.
  static boolean laidAt(List<Position> path, List<Section> profile, Position cell) {
    for (int s = 0; s + 1 < path.size(); s++) {
      Position from = path.get(s);
      Position to = path.get(s + 1);
      long[] right = right(from, to);

      for (Section section : profile) {
        Movement movement = movement(right, section.across(), section.up());
        if (onSegment(from, to, movement, cell)) {
          return true;
        }
      }
    }

    return false;
  }

  /// Whether a cell is one of the cells of the straight segment from `from` to `to`, wherever the
  /// bounds lie.
  static boolean onSegment(Position from, Position to, Position cell) {
    return onSegment(from, to, new Movement(0, 0, 0, 0), cell);
  }

  /// Whether a cell is one of the cells of the segment from `from` to `to` once each is moved by
  /// the movement, which moves the whole segment alike.
  private static boolean onSegment(Position from, Position to, Movement movement, Position cell) {
    BigInteger across = BigInteger.valueOf(movement.across());
    BigInteger[] offset = {
      BigInteger.valueOf(cell.x())
          .subtract(BigInteger.valueOf(from.x()))
          .subtract(across.multiply(BigInteger.valueOf(movement.rightX()))),
      BigInteger.valueOf(cell.y())
          .subtract(BigInteger.valueOf(from.y()))
          .subtract(BigInteger.valueOf(movement.up())),
      BigInteger.valueOf(cell.z())
          .subtract(BigInteger.valueOf(from.z()))
          .subtract(across.multiply(BigInteger.valueOf(movement.rightZ())))
    };
    BigInteger[] d = {
      BigInteger.valueOf(to.x()).subtract(BigInteger.valueOf(from.x())),
      BigInteger.valueOf(to.y()).subtract(BigInteger.valueOf(from.y())),
      BigInteger.valueOf(to.z()).subtract(BigInteger.valueOf(from.z()))
    };

    BigInteger n = d[0].abs().max(d[1].abs()).max(d[2].abs());
    if (n.signum() == 0) {
      return offset[0].signum() == 0 && offset[1].signum() == 0 && offset[2].signum() == 0;
    }

    // The axis that runs the whole length steps once per cell, so the cell's offset along it is the
    // index of the cell on the segment.
    int axis = d[0].abs().equals(n) ? 0 : d[1].abs().equals(n) ? 1 : 2;
    BigInteger index = offset[axis].multiply(BigInteger.valueOf(d[axis].signum()));
    if (index.signum() < 0 || index.compareTo(n) > 0) {
      return false;
    }

    BigInteger twice = n.shiftLeft(1);
    for (int a = 0; a < offset.length; a++) {
      BigInteger step = index.shiftLeft(1).multiply(d[a]).add(n);
      if (!floorDiv(step, twice).equals(offset[a])) {
        return false;
      }
    }

    return true;
  }

  /// The cell a stamp gives the part at an offset, when the stamp starts at `origin` and is turned
  /// by quarter turns, or none when a `long` cannot hold it.
  static Optional<Position> stamped(Position origin, Position offset, int turns) {
    BigInteger dx = BigInteger.valueOf(offset.x());
    BigInteger dz = BigInteger.valueOf(offset.z());

    // A quarter turn takes (dx, dy, dz) to (-dz, dy, dx).
    for (int turn = 0; turn < turns; turn++) {
      BigInteger x = dz.negate();
      dz = dx;
      dx = x;
    }

    return exact(
        BigInteger.valueOf(origin.x()).add(dx),
        BigInteger.valueOf(origin.y()).add(BigInteger.valueOf(offset.y())),
        BigInteger.valueOf(origin.z()).add(dz));
  }

  /// The points of a slot along a path whose anchors resolved to the cells.
  SlotPoints slotPoints(List<Position> path, Slot slot) {
    // As for a sweep's sections, the cells of a segment stay inside the bounds when its first
    // and last do. A later segment's first cell is a cell of the segment before, which that
    // segment moves, so a later segment moves only the cells after its first.
    for (int s = 0; s + 1 < path.size(); s++) {
      Segment span = new Segment(path.get(s), path.get(s + 1));
      long[] right = right(span.from(), span.to());
      Movement movement = movement(right, slot.across(), slot.up());
      Position from = span.from();
      Position to = span.to();
      if (s > 0 && from.equals(to)) {
        continue;
      }
      Optional<Position> first = s == 0 ? moved(from, movement) : movedSecond(span, movement);
      if (first.isEmpty() || moved(to, movement).isEmpty()) {
        return new SlotPoints(true, List.of());
      }
    }

    var points = new ArrayList<SlotPoint>();
    long index = 0;
    for (int s = 0; s + 1 < path.size(); s++) {
      long[] right = right(path.get(s), path.get(s + 1));
      Movement movement = movement(right, slot.across(), slot.up());
      int turns = turns(path.get(s), path.get(s + 1));
      // The cells of the segment as the path has them, each moved below: a later segment's first
      // cell moved by its own right may lie outside the bounds, and is not a point.
      List<Position> cells = segment(path.get(s), path.get(s + 1));
      for (int c = s == 0 ? 0 : 1; c < cells.size(); c++, index++) {
        if (index % slot.every() == 0) {
          points.add(new SlotPoint(moved(cells.get(c), movement).orElseThrow(), turns));
        }
      }
    }

    return new SlotPoints(false, points);
  }

  /// The section that gives each cell of a profile laid along a path its part, as the section's
  /// index in the profile, or none when a section, moved at either end of a segment, lies outside
  /// the bounds.
  Optional<SortedMap<Position, Integer>> laid(List<Position> path, List<Section> profile) {
    // Each coordinate of a segment's cells runs from its first cell's to its last's, so a sweep
    // stays inside the bounds when each end of each segment, moved by each section, does.
    for (int s = 0; s + 1 < path.size(); s++) {
      long[] right = right(path.get(s), path.get(s + 1));
      for (Section section : profile) {
        Movement movement = movement(right, section.across(), section.up());
        if (moved(path.get(s), movement).isEmpty() || moved(path.get(s + 1), movement).isEmpty()) {
          return Optional.empty();
        }
      }
    }

    var placed = new TreeMap<Position, Integer>(BOTTOM_UP);
    for (int s = 0; s + 1 < path.size(); s++) {
      long[] right = right(path.get(s), path.get(s + 1));
      for (int p = 0; p < profile.size(); p++) {
        Section section = profile.get(p);
        Movement movement = movement(right, section.across(), section.up());
        Position start = moved(path.get(s), movement).orElseThrow();
        Position end = moved(path.get(s + 1), movement).orElseThrow();
        for (Position at : segment(start, end)) {
          placed.merge(at, p, (was, now) -> outranks(profile, now, was) ? now : was);
        }
      }
    }

    return Optional.of(placed);
  }

  /// Finds the seam cell of each section at each end of a sweep's path: the cell the section
  /// reaches at the end, one step on along the way the end's segment faces, or back from the first
  /// end, against it.
  Seams seams(List<Position> path, List<Section> profile) {
    var cells = new TreeSet<Position>(BOTTOM_UP);
    boolean outside = false;
    int last = path.size() - 1;
    Segment firstSegment = new Segment(path.get(0), path.get(1));
    Segment lastSegment = new Segment(path.get(last - 1), path.get(last));

    for (Section section : profile) {
      Optional<Position> first = seam(path.get(0), firstSegment, section, -1);
      Optional<Position> end = seam(path.get(last), lastSegment, section, 1);
      for (Optional<Position> seam : List.of(first, end)) {
        if (seam.isPresent()) {
          cells.add(seam.get());
        } else {
          outside = true;
        }
      }
    }

    return new Seams(cells, outside);
  }

  /// The cell one step from the cell a section reaches at a terminal, along the facing of the
  /// segment from `from` to `to` when `way` is 1 and against it when `way` is -1, when it lies
  /// inside the bounds.
  private Optional<Position> seam(Position terminal, Segment segment, Section section, int way) {
    long[] facing = facing(segment.from(), segment.to());
    Movement movement =
        movement(right(segment.from(), segment.to()), section.across(), section.up());

    Optional<Position> reached = moved(terminal, movement);
    return reached
        .flatMap(cell ->
            exact(
                BigInteger.valueOf(cell.x()).add(BigInteger.valueOf(way * facing[0])),
                BigInteger.valueOf(cell.y()),
                BigInteger.valueOf(cell.z()).add(BigInteger.valueOf(way * facing[1]))))
        .filter(cell -> Boxes.contains(bounds, new Box(cell, cell)));
  }

  /// A cell moved `across` cells toward a segment's right and `up` cells up, as a section or a slot
  /// moves it, when it lies inside the bounds.
  private Optional<Position> moved(Position at, Movement movement) {
    return moved(
        new ExactPoint(
            BigInteger.valueOf(at.x()), BigInteger.valueOf(at.y()), BigInteger.valueOf(at.z())),
        movement);
  }

  /// The second cell of a segment of more than one cell, moved the way a cell is moved above. The
  /// cell lies between the segment's anchors, so it fits a `long`, but only the move can overflow,
  /// and this builds the cell without building the whole segment.
  private Optional<Position> movedSecond(Segment segment, Movement movement) {
    Position from = segment.from();
    Position to = segment.to();
    BigInteger[] d = {
      BigInteger.valueOf(to.x()).subtract(BigInteger.valueOf(from.x())),
      BigInteger.valueOf(to.y()).subtract(BigInteger.valueOf(from.y())),
      BigInteger.valueOf(to.z()).subtract(BigInteger.valueOf(from.z()))
    };

    BigInteger n = d[0].abs().max(d[1].abs()).max(d[2].abs());
    BigInteger twice = n.shiftLeft(1);

    return moved(
        new ExactPoint(
            BigInteger.valueOf(from.x()).add(floorDiv(d[0].shiftLeft(1).add(n), twice)),
            BigInteger.valueOf(from.y()).add(floorDiv(d[1].shiftLeft(1).add(n), twice)),
            BigInteger.valueOf(from.z()).add(floorDiv(d[2].shiftLeft(1).add(n), twice))),
        movement);
  }

  /// The cell of the coordinates moved `across` and `up`, when it lies inside the bounds.
  private Optional<Position> moved(ExactPoint at, Movement movement) {
    BigInteger across = BigInteger.valueOf(movement.across());
    return exact(
            at.x().add(across.multiply(BigInteger.valueOf(movement.rightX()))),
            at.y().add(BigInteger.valueOf(movement.up())),
            at.z().add(across.multiply(BigInteger.valueOf(movement.rightZ()))))
        .filter(cell -> Boxes.contains(bounds, new Box(cell, cell)));
  }

  /// Groups a segment's direction with the section or slot offsets.
  private static Movement movement(long[] right, long across, long up) {
    return new Movement(right[0], right[1], across, up);
  }

  /// Whether the section of index `now` outranks that of index `was` for one cell of a sweep:
  /// higher by class and tag, or later when those rank neither.
  static boolean outranks(List<Section> profile, int now, int was) {
    int rank = PART_RANK.compare(profile.get(now).part(), profile.get(was).part());
    return rank > 0 || (rank == 0 && now > was);
  }

  /// The x and the z of the direction a segment faces: east or west when the segment runs at least
  /// as far in x as in z, else south or north.
  static long[] facing(Position from, Position to) {
    BigInteger dx = BigInteger.valueOf(to.x()).subtract(BigInteger.valueOf(from.x()));
    BigInteger dz = BigInteger.valueOf(to.z()).subtract(BigInteger.valueOf(from.z()));
    if (dx.abs().compareTo(dz.abs()) >= 0) {
      return dx.signum() >= 0 ? new long[] {1, 0} : new long[] {-1, 0};
    }
    return dz.signum() > 0 ? new long[] {0, 1} : new long[] {0, -1};
  }

  /// The x and the z of the direction to the right of a segment: a quarter turn from the one it
  /// faces.
  private static long[] right(Position from, Position to) {
    long[] facing = facing(from, to);
    // A quarter turn takes (x, z) to (-z, x).
    return new long[] {-facing[1], facing[0]};
  }

  /// The quarter turns that take east to the direction a segment faces: 0 for east, 1 for south, 2
  /// for west and 3 for north.
  private static int turns(Position from, Position to) {
    long[] facing = facing(from, to);
    if (facing[0] != 0) {
      return facing[0] > 0 ? 0 : 2;
    }
    return facing[1] > 0 ? 1 : 3;
  }

  /// The cells of a straight segment, each the one nearest the line, a half rounded up.
  static List<Position> segment(Position from, Position to) {
    BigInteger[] d = {
      BigInteger.valueOf(to.x()).subtract(BigInteger.valueOf(from.x())),
      BigInteger.valueOf(to.y()).subtract(BigInteger.valueOf(from.y())),
      BigInteger.valueOf(to.z()).subtract(BigInteger.valueOf(from.z()))
    };
    BigInteger n = d[0].abs().max(d[1].abs()).max(d[2].abs());
    if (n.signum() == 0) {
      return List.of(from);
    }

    var cells = new ArrayList<Position>();
    if (n.compareTo(BigInteger.valueOf(SHORT_SEGMENT)) <= 0) {
      long length = n.longValueExact();
      long dx = d[0].longValueExact();
      long dy = d[1].longValueExact();
      long dz = d[2].longValueExact();
      for (long i = 0; i <= length; i++) {
        cells.add(
            new Position(
                from.x() + Math.floorDiv(2 * i * dx + length, 2 * length),
                from.y() + Math.floorDiv(2 * i * dy + length, 2 * length),
                from.z() + Math.floorDiv(2 * i * dz + length, 2 * length)));
      }

      return cells;
    }

    for (BigInteger i = BigInteger.ZERO; i.compareTo(n) <= 0; i = i.add(BigInteger.ONE)) {
      cells.add(cellAt(from, to, i));
    }

    return cells;
  }

  /// How many steps a straight segment has: one less than its cells.
  static BigInteger steps(Position from, Position to) {
    return difference(from.x(), to.x())
        .abs()
        .max(difference(from.y(), to.y()).abs())
        .max(difference(from.z(), to.z()).abs());
  }

  /// The step of a segment at which its cell is level with a given cell along the axis that runs
  /// the segment's whole length, below 0 or past its last step when no cell of it is.
  static BigInteger stepAt(Position from, Position to, Position cell) {
    BigInteger n = steps(from, to);
    BigInteger dx = difference(from.x(), to.x());
    BigInteger dy = difference(from.y(), to.y());
    if (dx.abs().equals(n)) {
      return difference(from.x(), cell.x()).multiply(BigInteger.valueOf(dx.signum()));
    }
    if (dy.abs().equals(n)) {
      return difference(from.y(), cell.y()).multiply(BigInteger.valueOf(dy.signum()));
    }
    BigInteger dz = difference(from.z(), to.z());
    return difference(from.z(), cell.z()).multiply(BigInteger.valueOf(dz.signum()));
  }

  /// The cell of a segment of more than one cell at a step from 0 to its last.
  static Position cellAt(Position from, Position to, BigInteger step) {
    BigInteger n = steps(from, to);
    return new Position(
        along(from.x(), to.x(), step, n),
        along(from.y(), to.y(), step, n),
        along(from.z(), to.z(), step, n));
  }

  private static long along(long from, long to, BigInteger step, BigInteger steps) {
    BigInteger twice = step.shiftLeft(1).multiply(difference(from, to)).add(steps);
    return BigInteger.valueOf(from).add(floorDiv(twice, steps.shiftLeft(1))).longValueExact();
  }

  /// How far one coordinate is from another, which a `long` may not hold.
  static BigInteger difference(long from, long to) {
    return BigInteger.valueOf(to).subtract(BigInteger.valueOf(from));
  }

  /// The quotient of the division, rounded toward negative infinity.
  private static BigInteger floorDiv(BigInteger dividend, BigInteger divisor) {
    BigInteger[] division = dividend.divideAndRemainder(divisor);
    return division[1].signum() < 0 ? division[0].subtract(BigInteger.ONE) : division[0];
  }

  /// The cell of the coordinates, or none when a `long` cannot hold one of them.
  private static Optional<Position> exact(BigInteger x, BigInteger y, BigInteger z) {
    if (x.bitLength() >= Long.SIZE || y.bitLength() >= Long.SIZE || z.bitLength() >= Long.SIZE) {
      return Optional.empty();
    }

    return Optional.of(new Position(x.longValue(), y.longValue(), z.longValue()));
  }
}
