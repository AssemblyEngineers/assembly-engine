package org.assemblyengine.build.fixtures;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.LongStream;
import org.assemblyengine.build.fixtures.CurvedPaths.Cell;
import org.assemblyengine.build.fixtures.CurvedPaths.Corner;
import org.assemblyengine.build.fixtures.CurvedPaths.Laying;

/// The band of a path between two offsets, worked out from the band contract alone: the cells of
/// its lines at each whole offset, and the holes they leave in plan, the cells on no line whose
/// group of such cells lies wholly within a distance of the lines that grows with the band's width.
/// Each line cell has the offset of least size of the lines it is on, and each hole the offset and
/// the y of its neighbors, round by round. The lines come from the walked paths model; nothing here
/// is shared with the engine.
final class Bands {
  /// The largest size of an offset a band takes, for every laying.
  static final long BOUND = 33554432L;

  // The four face steps in plan.
  private static final long[][] STEPS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

  // The order of the cells a column or a hole takes its offset and y from: the offset of least
  // size,
  // the negative one of two, then the lowest y.
  private static final Comparator<BandCell> KEY =
      Comparator.<BandCell>comparingLong(cell -> Math.abs(cell.across()))
          .thenComparingLong(BandCell::across)
          .thenComparingLong(BandCell::y);

  private static final Comparator<BandCell> ORDER =
      Comparator.comparingLong(BandCell::y)
          .thenComparingLong(BandCell::z)
          .thenComparingLong(BandCell::x);

  private static final Comparator<Spot> PLAN =
      Comparator.comparingLong(Spot::z).thenComparingLong(Spot::x);

  private Bands() {}

  /// A cell of a band and its offset.
  record BandCell(long x, long y, long z, long across) {
    Spot spot() {
      return new Spot(x, z);
    }
  }

  /// A column, a cell's place in plan.
  record Spot(long x, long z) {}

  /// The cells of the band from `from` to `to`, in ascending order of y, then z, then x; empty when
  /// the band is refused.
  static Optional<List<BandCell>> band(List<Corner> corners, Laying laying, long from, long to) {
    if (refused(corners, laying, from, to)) {
      return Optional.empty();
    }

    var cells = new ArrayList<BandCell>(lineCells(corners, laying, from, to));
    holeGroups(corners, laying, from, to).forEach(cells::addAll);
    cells.sort(ORDER);
    return Optional.of(List.copyOf(cells));
  }

  /// Whether a band cannot be laid: `from` above `to`, an end outside the bound, or a walked path
  /// unfit at one of its offsets.
  static boolean refused(List<Corner> corners, Laying laying, long from, long to) {
    if (from > to || from < -BOUND || to > BOUND) {
      return true;
    }
    Set<Long> acrosses = new TreeSet<>();
    LongStream.rangeClosed(from, to).forEach(acrosses::add);
    return CurvedPaths.refusal(corners, laying, acrosses).isPresent();
  }

  /// The distance in plan within which a group of cells on no line is a hole, for a band of `width`
  /// lines: half the width rounded down, and at least 1.
  static long reach(long width) {
    return Math.max(1, width / 2);
  }

  /// The holes of a band that can be laid, in groups each joined by face steps through holes, every
  /// hole with its offset and its y; the groups in the order of their first hole in plan.
  static List<List<BandCell>> holeGroups(List<Corner> corners, Laying laying, long from, long to) {
    Map<Spot, BandCell> keys = new HashMap<>();
    lineCells(corners, laying, from, to)
        .forEach(cell -> keys.merge(cell.spot(), cell, (a, b) -> KEY.compare(a, b) <= 0 ? a : b));
    Set<Spot> holes = holes(keys.keySet(), reach(to - from + 1));
    Map<Spot, BandCell> found = keyed(keys, holes);

    var groups = new ArrayList<List<BandCell>>();
    var grouped = new HashSet<Spot>();
    for (Spot hole : holes.stream().sorted(PLAN).toList()) {
      if (grouped.add(hole)) {
        Set<Spot> group = flood(hole, holes::contains);
        grouped.addAll(group);
        groups.add(group.stream().sorted(PLAN).map(found::get).toList());
      }
    }
    return List.copyOf(groups);
  }

  // Each cell on a line of the band, with the offset of least size of the lines it is on, a tie to
  // the negative one.
  private static List<BandCell> lineCells(List<Corner> corners, Laying laying, long from, long to) {
    var cells = new HashMap<List<Long>, Long>();
    for (long across = from; across <= to; across++) {
      for (Cell cell : CurvedPaths.cells(corners, laying, across)) {
        cells.merge(List.of(cell.x(), cell.y(), cell.z()), across, Bands::nearer);
      }
    }

    var list = new ArrayList<BandCell>();
    cells.forEach((at, across) -> list.add(new BandCell(at.get(0), at.get(1), at.get(2), across)));
    return list;
  }

  // Of two offsets, the one of lesser size, a tie to the negative one.
  private static long nearer(long a, long b) {
    if (Math.abs(a) != Math.abs(b)) {
      return Math.abs(a) < Math.abs(b) ? a : b;
    }
    return Math.min(a, b);
  }

  // The holes in plan: each column on no line whose group of such columns lies wholly within
  // `reach`
  // of a line column. A walk is followed from each column beside a line and stops at the first
  // column farther than that, so it visits only columns within `reach` of a line and the ones next
  // to them.
  private static Set<Spot> holes(Set<Spot> lines, long reach) {
    var holes = new HashSet<Spot>();
    var open = new HashSet<Spot>();
    for (Spot start : beside(lines)) {
      if (!holes.contains(start) && !open.contains(start)) {
        enclosed(start, lines, reach, open).ifPresent(holes::addAll);
      }
    }
    return holes;
  }

  // The columns on no line that share a face with a line column, in order.
  private static List<Spot> beside(Set<Spot> lines) {
    var beside = new TreeSet<Spot>(PLAN);
    for (Spot spot : lines) {
      for (long[] step : STEPS) {
        var next = new Spot(spot.x() + step[0], spot.z() + step[1]);
        if (!lines.contains(next)) {
          beside.add(next);
        }
      }
    }
    return List.copyOf(beside);
  }

  // The group of columns on no line that holds `start`, when every one of them is within `reach` of
  // a
  // line column; otherwise empty, with the columns visited added to `open`.
  private static Optional<Set<Spot>> enclosed(
      Spot start, Set<Spot> lines, long reach, Set<Spot> open) {
    var reached = new HashSet<Spot>(List.of(start));
    var queue = new ArrayDeque<Spot>(List.of(start));
    while (!queue.isEmpty()) {
      Spot spot = queue.removeFirst();
      if (open.contains(spot) || !near(spot, lines, reach)) {
        open.addAll(reached);
        return Optional.empty();
      }

      for (long[] step : STEPS) {
        var next = new Spot(spot.x() + step[0], spot.z() + step[1]);
        if (!lines.contains(next) && reached.add(next)) {
          queue.addLast(next);
        }
      }
    }
    return Optional.of(reached);
  }

  /// Whether a line column lies within `reach` of a column along x and along z.
  static boolean near(Spot spot, Set<Spot> lines, long reach) {
    for (long dx = -reach; dx <= reach; dx++) {
      for (long dz = -reach; dz <= reach; dz++) {
        if (lines.contains(new Spot(spot.x() + dx, spot.z() + dz))) {
          return true;
        }
      }
    }
    return false;
  }

  // Each hole with its offset and y, round by round: in each round every hole without one that
  // shares a face with a column that has one takes the first of theirs in the key order.
  private static Map<Spot, BandCell> keyed(Map<Spot, BandCell> lineKeys, Set<Spot> holes) {
    var known = new HashMap<Spot, BandCell>(lineKeys);
    var found = new HashMap<Spot, BandCell>();
    var left = new TreeSet<Spot>(PLAN);
    left.addAll(holes);

    while (!left.isEmpty()) {
      var round = new HashMap<Spot, BandCell>();
      for (Spot hole : left) {
        neighbors(hole, known)
            .ifPresent(
                key -> round.put(hole, new BandCell(hole.x(), key.y(), hole.z(), key.across())));
      }
      if (round.isEmpty()) {
        throw new IllegalStateException("a hole shares a face with no cell of the band");
      }

      known.putAll(round);
      found.putAll(round);
      left.removeAll(round.keySet());
    }
    return found;
  }

  // The first in the key order of the keys of the columns beside a hole that have one.
  private static Optional<BandCell> neighbors(Spot hole, Map<Spot, BandCell> known) {
    Optional<BandCell> best = Optional.empty();
    for (long[] step : STEPS) {
      BandCell key = known.get(new Spot(hole.x() + step[0], hole.z() + step[1]));
      if (key != null && best.map(b -> KEY.compare(key, b) < 0).orElse(true)) {
        best = Optional.of(key);
      }
    }
    return best;
  }

  // The columns a walk of face steps through columns that pass a test reaches from one that does.
  private static Set<Spot> flood(Spot start, Predicate<Spot> through) {
    var reached = new HashSet<Spot>(List.of(start));
    var queue = new ArrayDeque<Spot>(List.of(start));
    while (!queue.isEmpty()) {
      Spot spot = queue.removeFirst();
      for (long[] step : STEPS) {
        var next = new Spot(spot.x() + step[0], spot.z() + step[1]);
        if (through.test(next) && reached.add(next)) {
          queue.addLast(next);
        }
      }
    }
    return reached;
  }
}
