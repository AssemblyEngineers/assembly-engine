package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.plan.lower.CellGeometry.Seams;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoint;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// Works out where a walked sweep's sections, slots and seams land: the cells of the walked [Path]
/// of its resolved positions and radii, each moved by a section or a slot. The path is walked
/// whether its corners are rounded or sharp.
///
/// A path that cannot be laid, at all or at the offset of a section or of 0, gives no outcome. A
/// sweep with a cell outside the bounds is refused without a cell, as a straight one is.
///
/// @param bounds the box of the site; a cell outside it is never given
record CurvedGeometry(Box bounds) {
  /// The path of a sweep, which can be laid at the offset 0 that its slots count along and at the
  /// offset of each section. Its cells are visited where they are needed and never held, since a
  /// path the contract accepts can be far longer than the site.
  record Lines(Path path) {}

  /// The first and the last cell of a line.
  private record Ends(Path.Cell first, Path.Cell last) {}

  /// How a walked sweep was laid.
  sealed interface Laid {
    /// The path cannot be laid.
    record Unfit() implements Laid {}

    /// The lines of the path.
    record Within(Lines lines) implements Laid {}
  }

  /// Lays the line of a walked sweep at the offset 0 and at each offset of a section.
  Laid lay(List<Position> corners, List<Long> radii, Path.Laying laying, List<Section> profile) {
    Path path;
    try {
      path = new Path(corners, radii, laying);
    } catch (IllegalArgumentException unfit) {
      return new Laid.Unfit();
    }

    var acrosses = new TreeSet<Long>();
    acrosses.add(0L);
    profile.forEach(section -> acrosses.add(section.across()));

    for (long across : acrosses) {
      if (!path.fitsAt(across)) {
        return new Laid.Unfit();
      }
    }

    return new Laid.Within(new Lines(path));
  }

  /// The section that gives each cell its part, as the section's index in the profile, none when a
  /// cell lies outside the bounds. The walk of a line ends at its first cell outside, so what is
  /// held is the cells inside.
  Optional<SortedMap<Position, Integer>> sections(Lines lines, List<Section> profile) {
    var placed = new TreeMap<Position, Integer>(BOTTOM_UP);

    for (int p = 0; p < profile.size(); p++) {
      Section section = profile.get(p);
      int now = p;
      boolean inside =
          lines
              .path()
              .visit(
                  section.across(),
                  cell -> {
                    Optional<Position> at = raised(cell.at(), section.up());
                    at.ifPresent(position ->
                        placed.merge(
                            position,
                            now,
                            (was, later) ->
                                CellGeometry.outranks(profile, later, was) ? later : was));
                    return at.isPresent();
                  });
      if (!inside) {
        return Optional.empty();
      }
    }

    return Optional.of(placed);
  }

  /// Whether a section of the profile, laid along the path, reaches a cell, wherever the bounds
  /// are. The walk of a line ends where it reaches the cell.
  boolean reaches(Lines lines, List<Section> profile, Position target) {
    for (Section section : profile) {
      boolean passed =
          lines.path().visit(section.across(), cell -> !raisedTo(cell.at(), section.up(), target));
      if (!passed) {
        return true;
      }
    }

    return false;
  }

  /// Whether a cell moved up is at the target.
  private static boolean raisedTo(Position at, long up, Position target) {
    long raised = at.y() + up;
    boolean wrapped = ((at.y() ^ raised) & (up ^ raised)) < 0;
    return !wrapped && at.x() == target.x() && at.z() == target.z() && raised == target.y();
  }

  /// The points of a slot: the cells of the path at 0 whose index is a multiple of the slot's
  /// `every`, each moved by the slot toward the right of the way it faces. The walk ends at the
  /// first point outside the bounds.
  SlotPoints slotPoints(Lines lines, Slot slot) {
    var points = new ArrayList<SlotPoint>();
    long[] index = {0};

    boolean inside =
        lines
            .path()
            .visit(
                0,
                station -> {
                  boolean due = index[0]++ % slot.every() == 0;
                  if (!due) {
                    return true;
                  }

                  Optional<Position> at = moved(station, slot.across(), slot.up());
                  at.ifPresent(point -> points.add(new SlotPoint(point, turns(station.facing()))));
                  return at.isPresent();
                });

    return inside ? new SlotPoints(false, points) : new SlotPoints(true, List.of());
  }

  /// The first and the last cell of the line at an offset.
  private Ends ends(Lines lines, long across) {
    var ends = new Path.Cell[2];
    lines
        .path()
        .visit(
            across,
            cell -> {
              ends[0] = ends[0] == null ? cell : ends[0];
              ends[1] = cell;
              return true;
            });

    return new Ends(ends[0], ends[1]);
  }

  /// The cells one step past each end of each section's line, along the facing of the first and the
  /// last leg of the path, that lie inside the bounds, and whether one lies outside them.
  Seams seams(List<Position> corners, Lines lines, List<Section> profile) {
    var cells = new TreeSet<Position>(BOTTOM_UP);
    boolean outside = false;
    int last = corners.size() - 1;
    long[] start = CellGeometry.facing(corners.get(0), corners.get(1));
    long[] end = CellGeometry.facing(corners.get(last - 1), corners.get(last));

    for (Section section : profile) {
      Ends line = ends(lines, section.across());
      outside |= !seam(cells, line.first().at(), section.up(), start, -1);
      outside |= !seam(cells, line.last().at(), section.up(), end, 1);
    }

    return new Seams(cells, outside);
  }

  /// Adds the cell one step from a section's end cell along a facing, and says whether it lies
  /// inside the bounds.
  private boolean seam(
      SortedSet<Position> cells, Position reached, long up, long[] facing, int way) {
    var seam =
        new Position(
            reached.x() + way * facing[0], reached.y() + up, reached.z() + way * facing[1]);
    if (!within(seam)) {
      return false;
    }

    cells.add(seam);
    return true;
  }

  /// Whether a cell lies inside the bounds.
  boolean within(Position cell) {
    return Boxes.contains(bounds, new Box(cell, cell));
  }

  /// The cell moved up, when it lies inside the bounds.
  private Optional<Position> raised(Position at, long up) {
    return moved(at, 0, 0, up);
  }

  private Optional<Position> moved(Path.Cell station, long across, long up) {
    int[] right = right(station.facing());
    return moved(station.at(), across * right[0], across * right[1], up);
  }

  /// The cell moved by `dx`, `dz` and `up`, when it fits a `long` and lies inside the bounds.
  private Optional<Position> moved(Position at, long dx, long dz, long up) {
    try {
      var cell =
          new Position(
              Math.addExact(at.x(), dx), Math.addExact(at.y(), up), Math.addExact(at.z(), dz));
      return Optional.of(cell).filter(this::within);
    } catch (ArithmeticException tooFar) {
      return Optional.empty();
    }
  }

  /// The x and the z of the direction a quarter turn clockwise from a side.
  static int[] right(Side facing) {
    return switch (facing) {
      case EAST -> new int[] {0, 1};
      case SOUTH -> new int[] {-1, 0};
      case WEST -> new int[] {0, -1};
      case NORTH, UP, DOWN -> new int[] {1, 0};
    };
  }

  /// The quarter turns that take east to a side.
  static int turns(Side facing) {
    return switch (facing) {
      case EAST -> 0;
      case SOUTH -> 1;
      case WEST -> 2;
      case NORTH, UP, DOWN -> 3;
    };
  }
}
