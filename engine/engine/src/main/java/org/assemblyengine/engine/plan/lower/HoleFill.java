package org.assemblyengine.engine.plan.lower;

import static java.math.BigInteger.ONE;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.lines.Band;

/// The holes a sweep fills between its sections side by side. At a height, the sections that set it
/// have offsets in runs of whole numbers in a row, and each hole of the band of a run, from its
/// least offset to its greatest, takes the part of each section of the run at the hole's offset,
/// moved up by the height.
///
/// A fixed profile has the same runs at every station, and each group of holes is closed in by its
/// band's lines, every cell of which is of some station's stretch, so every group of every run is
/// filled. A keyed profile is filled station by station (see [VaryingSweep]).
final class HoleFill {
  private HoleFill() {}

  /// A hole a section fills: the cell, moved up by the section's height, and the index of the
  /// section among the profile's kept sections.
  record Filled(Position at, int section) {}

  /// A run of whole offsets in a row, both ends included.
  record Run(long from, long to) {
    boolean holds(long across) {
      return across >= from && across <= to;
    }
  }

  /// Whether a section's offset lies past the greatest a band takes.
  static boolean past(long across) {
    return across < -Band.BOUND || across > Band.BOUND;
  }

  /// The runs of a set of offsets: each longest list of whole numbers in a row that it holds, in
  /// ascending order.
  static List<Run> runs(SortedSet<Long> acrosses) {
    var runs = new ArrayList<Run>();
    long start = 0;
    long last = 0;
    boolean open = false;
    for (long across : acrosses) {
      if (open && across == last + 1) {
        last = across;
        continue;
      }

      if (open) {
        runs.add(new Run(start, last));
      }
      start = across;
      last = across;
      open = true;
    }

    if (open) {
      runs.add(new Run(start, last));
    }
    return runs;
  }

  /// The holes a fixed profile of sections each one cell high fills along a path: at each height a
  /// section sets, each group of holes beside a line of the band of each run, from inside the
  /// bounds, each hole filled by each kept section at its offset that sets the height. Its runs are
  /// those of every section of the profile, kept or not. None when a hole a kept section fills lies
  /// outside the bounds, or a line's cell at a coordinate a `long` cannot hold.
  ///
  /// @param kept whether the parts of a section set cells
  static Optional<List<Filled>> fixed(
      Path path, List<Section> profile, Predicate<Section> kept, Box bounds) {
    List<Kept> keeping = keeping(profile, kept);
    var filled = new ArrayList<Filled>();
    try {
      for (long height : heights(profile)) {
        for (Run run : runs(acrossesAt(profile, height))) {
          for (Band.Group group : Band.near(path, run.from(), run.to(), bounds).groups()) {
            if (!fill(group, height, keeping, bounds, filled)) {
              return Optional.empty();
            }
          }
        }
      }
    } catch (IllegalArgumentException tooFar) {
      // A cell of a segmented path's line that a `long` cannot hold lies outside any bounds.
      return Optional.empty();
    }
    return Optional.of(filled);
  }

  /// Adds what each kept section that sets a height fills of a group's holes at its offset, and
  /// says whether each such cell lies inside the bounds.
  private static boolean fill(
      Band.Group group, long height, List<Kept> keeping, Box bounds, List<Filled> filled) {
    for (Path.BandCell hole : group.holes()) {
      for (Kept kept : keeping) {
        Section section = kept.section();
        if (section.up() != height || section.across() != hole.across()) {
          continue;
        }

        Optional<Position> at = raised(hole.at(), height).filter(cell -> within(bounds, cell));
        if (at.isEmpty()) {
          return false;
        }
        filled.add(new Filled(at.orElseThrow(), kept.index()));
      }
    }
    return true;
  }

  /// Whether a fixed profile of sections each one cell high fills a cell along a path, wherever the
  /// bounds are. Only a line's cells near the cell are held, wider only where a walk from it needs.
  /// A walked line is read whole to find them, and a segmented line works out only the steps of
  /// each segment that lie near the cell. A cell of a segmented path farther in plan from every
  /// segment than a hole can lie is answered before any line is read. A line's cell at a coordinate
  /// a `long` cannot hold fills nothing.
  static boolean fills(Path path, List<Section> profile, Position target) {
    if (path.laying() == Path.Laying.SEGMENTED && !nearSegment(path, profile, target)) {
      return false;
    }

    Map<Run, Band> bands = new LinkedHashMap<>();
    boolean filled = false;
    try {
      for (Section section : profile) {
        Band band =
            bands.computeIfAbsent(
                runOf(profile, section),
                r -> Band.near(path, r.from(), r.to(), new Box(target, target)));

        Optional<Band.Group> group = band.holes(target.x(), target.z());
        Optional<Position> base = lowered(target, section.up());
        filled |=
            base.isPresent()
                && group.filter(g -> holds(g, base.get(), section.across())).isPresent();
      }
    } catch (IllegalArgumentException tooFar) {
      // A cell of a segmented path's line that a `long` cannot hold lies outside any bounds, and
      // a band with one fills no cell.
      filled = false;
    }
    return filled;
  }

  /// The run of the sections that set a section's height that holds its offset.
  private static Run runOf(List<Section> profile, Section section) {
    return runs(acrossesAt(profile, section.up())).stream()
        .filter(run -> run.holds(section.across()))
        .findFirst()
        .orElseThrow();
  }

  /// Whether a group holds a hole at a cell with an offset.
  private static boolean holds(Band.Group group, Position at, long across) {
    return group.holes().stream().anyMatch(hole -> hole.at().equals(at) && hole.across() == across);
  }

  /// A section that sets cells, with its index among the profile's kept sections.
  private record Kept(Section section, int index) {}

  /// The sections that set cells, in the profile's order, each with its index among them.
  private static List<Kept> keeping(List<Section> profile, Predicate<Section> kept) {
    var keeping = new ArrayList<Kept>();
    for (Section section : profile) {
      if (kept.test(section)) {
        keeping.add(new Kept(section, keeping.size()));
      }
    }
    return keeping;
  }

  /// Whether a cell lies near enough in plan to a segment of a segmented path to be a hole of a
  /// band of the profile's runs. A hole lies within the reach of a line column along x and along z,
  /// and a line's cell lies within its offset and a half of a point of its segment, so a hole lies
  /// within the greatest reach, the greatest offset and one of a segment. The test is of what that
  /// implies: inside the segment's box grown by that much, and within its square root of two of the
  /// segment's line, so it never passes over a cell a hole can be at.
  static boolean nearSegment(Path path, List<Section> profile, Position target) {
    long greatest = 0;
    long reach = 1;
    for (Section section : profile) {
      greatest = Math.max(greatest, Math.abs(section.across()));
      Run run = runOf(profile, section);
      reach = Math.max(reach, (run.to() - run.from() + 1) / 2);
    }
    BigInteger distance = BigInteger.valueOf(reach).add(BigInteger.valueOf(greatest)).add(ONE);

    BigInteger px = BigInteger.valueOf(target.x());
    BigInteger pz = BigInteger.valueOf(target.z());
    List<Position> corners = path.corners();
    for (int s = 0; s + 1 < corners.size(); s++) {
      BigInteger ax = BigInteger.valueOf(corners.get(s).x());
      BigInteger az = BigInteger.valueOf(corners.get(s).z());
      BigInteger bx = BigInteger.valueOf(corners.get(s + 1).x());
      BigInteger bz = BigInteger.valueOf(corners.get(s + 1).z());
      boolean boxed =
          within(px, ax.min(bx).subtract(distance), ax.max(bx).add(distance))
              && within(pz, az.min(bz).subtract(distance), az.max(bz).add(distance));

      BigInteger dx = bx.subtract(ax);
      BigInteger dz = bz.subtract(az);
      BigInteger cross = dx.multiply(pz.subtract(az)).subtract(dz.multiply(px.subtract(ax)));
      // The distance bounds a hole along x and along z, not across the segment's line. A point
      // `distance` from the segment along both x and z, off a diagonal, lies `distance` times the
      // square root of two from its line, so the bound across the line is that, and its square is
      // twice the square of `distance`. The cross product is the distance from the line times the
      // segment's length, so both sides are squared and the length's square multiplies the right.
      // Random holes reach well inside this bound, but a proof needs the factor, not a sample.
      BigInteger reachSquared = distance.pow(2).shiftLeft(1).multiply(dx.pow(2).add(dz.pow(2)));
      if (boxed && cross.pow(2).compareTo(reachSquared) <= 0) {
        return true;
      }
    }
    return false;
  }

  private static boolean within(BigInteger value, BigInteger low, BigInteger high) {
    return value.compareTo(low) >= 0 && value.compareTo(high) <= 0;
  }

  /// The heights the sections set, in ascending order.
  private static SortedSet<Long> heights(List<Section> profile) {
    var heights = new TreeSet<Long>();
    profile.forEach(section -> heights.add(section.up()));
    return heights;
  }

  /// The offsets of the sections that set a height.
  private static SortedSet<Long> acrossesAt(List<Section> profile, long height) {
    var acrosses = new TreeSet<Long>();
    profile.stream()
        .filter(section -> section.up() == height)
        .forEach(section -> acrosses.add(section.across()));
    return acrosses;
  }

  /// A cell moved up, none when its y does not fit a `long`.
  private static Optional<Position> raised(Position at, long up) {
    try {
      return Optional.of(new Position(at.x(), Math.addExact(at.y(), up), at.z()));
    } catch (ArithmeticException tooFar) {
      return Optional.empty();
    }
  }

  /// A cell moved down, none when its y does not fit a `long`.
  private static Optional<Position> lowered(Position at, long down) {
    try {
      return Optional.of(new Position(at.x(), Math.subtractExact(at.y(), down), at.z()));
    } catch (ArithmeticException tooFar) {
      return Optional.empty();
    }
  }

  private static boolean within(Box bounds, Position cell) {
    return Boxes.contains(bounds, new Box(cell, cell));
  }
}
