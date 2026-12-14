package org.assemblyengine.engine.plan.lower;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.lines.CurvedLine;
import org.assemblyengine.extension.api.space.lines.LineCell;
import org.assemblyengine.extension.api.space.lines.SegmentedLine;

/// Walks the stations of a path in order, the cells of its line at 0, with each station's cell and
/// its stretch on the line of each of some offsets.
///
/// A station's cell on a line is the cell nearest it, the first of the nearest, from the cell of
/// the station before it to the last cell of a corner at or before the station's own corner. Its
/// stretch is the cells from its own cell up to the one before the next station's, its own alone
/// when the next station has the same cell, and to the end of the line for the last station.
///
/// That search can run to the end of a long leg, so each line is first read once into runs: the
/// pieces of one corner along which x and z each only grow or only shrink, each with the box of its
/// cells. A run whose box lies no nearer the station than the nearest cell found so far is passed
/// over, and the reading of a run stops where every cell after it is farther than that cell. A line
/// then holds only the cells from the current station's cell to the last one read near the next
/// station, and the runs, so nothing is held for each station, whatever the length of the path.
///
/// What a search reads grows with how far the line lies from the station, about three times that
/// distance past the cell it finds. A line is searched for the next station's cell only when that
/// cell or the station's stretch is asked for, or when the walk moves on, so a caller can judge the
/// station's own cell on each line first and stop before a line far outside the bounds is searched.
final class StationWalk {
  private final Iterator<LineCell> stations;
  private final ArrayDeque<LineCell> ahead = new ArrayDeque<>();
  private final SortedMap<Long, Line> lines = new TreeMap<>();
  private long index = -1;

  /// A walk of the stations of a path that can be laid at 0 and at each offset.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  StationWalk(Path path, SortedSet<Long> acrosses) {
    this.stations = cursor(path, 0);
    for (long across : acrosses) {
      lines.put(across, new Line(path, across));
    }
  }

  /// The cells of a path's line at an offset, each with the corner it is of, read as they are
  /// needed.
  static Iterator<LineCell> cursor(Path path, long across) {
    return switch (path.laying()) {
      case WALKED -> CurvedLine.cursor(path.corners(), path.radii(), across);
      case SEGMENTED -> SegmentedLine.cursor(path.corners(), across);
    };
  }

  /// Moves to the next station, and says whether there is one.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  boolean next() {
    if (index >= 0) {
      if (!last()) {
        lines.values().forEach(line -> line.search(ahead.getLast()));
      }
      ahead.removeFirst();
    }
    while (ahead.size() < 2 && stations.hasNext()) {
      ahead.addLast(stations.next());
    }

    if (ahead.isEmpty()) {
      return false;
    }

    index++;
    for (Line line : lines.values()) {
      if (index == 0) {
        line.start();
      } else {
        line.step();
      }
    }
    return true;
  }

  /// The index of the station, from 0.
  long index() {
    return index;
  }

  /// The station: its cell on the line at 0 and the way it faces.
  Path.Cell station() {
    return ahead.getFirst().cell();
  }

  /// Whether the station is the last.
  boolean last() {
    return ahead.size() == 1;
  }

  /// The station's cell on the line of an offset the walk holds.
  Path.Cell cell(long across) {
    return line(across).here().cell();
  }

  /// The next station's cell on the line of an offset the walk holds. There is a next station.
  Path.Cell ahead(long across) {
    Line line = line(across);
    line.search(ahead.getLast());
    return line.ahead().cell();
  }

  /// The station's stretch on the line of an offset the walk holds, in order.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  List<Path.Cell> stretch(long across) {
    Line line = line(across);
    if (last()) {
      return line.rest();
    }

    line.search(ahead.getLast());
    return line.stretch();
  }

  /// The line of an offset the walk holds.
  private Line line(long across) {
    Line line = lines.get(across);
    if (line == null) {
      throw new IllegalStateException("the walk holds no line at " + across);
    }
    return line;
  }

  /// A piece of a line of one corner along which x and z each only grow or only shrink, from the
  /// index of its first cell to that of its last, with the box of its cells in x and z.
  private record Run(
      long first, long last, int corner, long minX, long maxX, long minZ, long maxZ) {
    /// Whether no cell of the run lies nearer a station than a distance, squared: the box lies at
    /// least that far from it.
    boolean noNearer(Position station, BigInteger distance) {
      long dx = gap(station.x(), minX, maxX);
      long dz = gap(station.z(), minZ, maxZ);
      return square(dx, dz).compareTo(distance) >= 0;
    }

    /// How far a coordinate lies outside a range, as a difference a `long` may not hold whole, so
    /// it is clamped to the greatest `long`, which is still farther than any cell it is compared
    /// with is near.
    private static long gap(long value, long low, long high) {
      if (value < low) {
        return clamped(BigInteger.valueOf(low).subtract(BigInteger.valueOf(value)));
      }
      return value > high
          ? clamped(BigInteger.valueOf(value).subtract(BigInteger.valueOf(high)))
          : 0;
    }

    private static long clamped(BigInteger value) {
      return value.bitLength() < Long.SIZE ? value.longValue() : Long.MAX_VALUE;
    }
  }

  /// Reads a line once into its runs, each new where the corner changes or where x or z turns back.
  private static List<Run> runs(Iterator<LineCell> cells) {
    var runs = new ArrayList<Run>();
    var run = new Gathering();
    long index = 0;
    while (cells.hasNext()) {
      LineCell cell = cells.next();
      if (!run.takes(cell)) {
        runs.add(run.run());
        run = new Gathering();
      }

      run.add(cell, index++);
    }

    if (index > 0) {
      runs.add(run.run());
    }
    return runs;
  }

  /// The run being read: its first cell, its last, the ways x and z have moved along it, and its
  /// box.
  private static final class Gathering {
    private long first = -1;
    private long last;
    private int corner;
    private Position at = new Position(0, 0, 0);
    private int wayX;
    private int wayZ;
    private long minX = Long.MAX_VALUE;
    private long maxX = Long.MIN_VALUE;
    private long minZ = Long.MAX_VALUE;
    private long maxZ = Long.MIN_VALUE;

    /// Whether a cell goes on the run: of its corner, and moving x and z no way against how they
    /// have moved.
    boolean takes(LineCell cell) {
      if (first < 0) {
        return true;
      }

      Position next = cell.cell().at();
      int x = Long.compare(next.x(), at.x());
      int z = Long.compare(next.z(), at.z());
      return cell.corner() == corner && x * wayX >= 0 && z * wayZ >= 0;
    }

    /// Adds the cell of an index on the line, which goes on the run.
    void add(LineCell cell, long index) {
      Position next = cell.cell().at();
      if (first < 0) {
        first = index;
        corner = cell.corner();
      } else {
        wayX = wayX != 0 ? wayX : Long.compare(next.x(), at.x());
        wayZ = wayZ != 0 ? wayZ : Long.compare(next.z(), at.z());
      }

      last = index;
      at = next;
      minX = Math.min(minX, next.x());
      maxX = Math.max(maxX, next.x());
      minZ = Math.min(minZ, next.z());
      maxZ = Math.max(maxZ, next.z());
    }

    Run run() {
      return new Run(first, last, corner, minX, maxX, minZ, maxZ);
    }
  }

  /// The squared distance of a cell from a station in x and z, exactly.
  static BigInteger distance(Position cell, Position station) {
    try {
      return square(
          Math.subtractExact(cell.x(), station.x()), Math.subtractExact(cell.z(), station.z()));
    } catch (ArithmeticException far) {
      BigInteger dx = BigInteger.valueOf(cell.x()).subtract(BigInteger.valueOf(station.x()));
      BigInteger dz = BigInteger.valueOf(cell.z()).subtract(BigInteger.valueOf(station.z()));
      return dx.multiply(dx).add(dz.multiply(dz));
    }
  }

  /// The sum of two squares, exactly.
  private static BigInteger square(long dx, long dz) {
    try {
      return BigInteger.valueOf(
          Math.addExact(Math.multiplyExact(dx, dx), Math.multiplyExact(dz, dz)));
    } catch (ArithmeticException far) {
      BigInteger x = BigInteger.valueOf(dx);
      BigInteger z = BigInteger.valueOf(dz);
      return x.multiply(x).add(z.multiply(z));
    }
  }

  /// The line of one offset: its runs, and the cells read and not yet passed, from the current
  /// station's cell.
  private static final class Line {
    private final Path path;
    private final long across;
    // Read on the first search, so a line that is never searched is never read.
    private List<Run> runs = List.of();
    private final Iterator<LineCell> source;
    private final ArrayList<LineCell> held = new ArrayList<>();
    // The index on the line of the first cell held, and of the current and the next station's
    // cells, and the index of the run the current station's cell is in.
    private long base;
    private long here;
    private long next;
    private int run;
    // Whether the next station's cell has been found since the walk moved to the current station.
    private boolean found;

    Line(Path path, long across) {
      this.path = path;
      this.across = across;
      this.source = cursor(path, across);
    }

    LineCell here() {
      return at(here);
    }

    LineCell ahead() {
      return at(next);
    }

    /// Moves to the first station, whose cell is the line's first.
    void start() {
      here = 0;
      found = false;
      load(0);
    }

    /// Moves to the next station, whose cell was found ahead.
    void step() {
      here = next;
      found = false;
      drop(here);
      while (runs.get(run).last() < here) {
        run++;
      }
    }

    /// Finds the cell of the next station unless it has been found.
    void search(LineCell station) {
      if (found) {
        return;
      }

      // A line has a cell, so it has a run once it is read.
      if (runs.isEmpty()) {
        runs = runs(cursor(path, across));
      }
      find(station);
      found = true;
    }

    /// Finds the cell of the next station: the first nearest it from the current station's cell to
    /// the last cell of a corner at or before the next station's corner. A run no nearer than the
    /// cell found so far is passed over, and the reading of a run stops where the rest of it is
    /// farther (see [#beyond]).
    private void find(LineCell station) {
      Position at = station.cell().at();
      long best = here;
      BigInteger nearest = distance(here().cell().at(), at);

      for (int r = run; r < runs.size() && runs.get(r).corner() <= station.corner(); r++) {
        Run piece = runs.get(r);
        if (piece.last() <= here || piece.noNearer(at, nearest)) {
          continue;
        }

        long from = Math.max(piece.first(), here + 1);
        for (long cell = from; cell <= piece.last(); cell++) {
          load(cell);
          BigInteger now = distance(at(cell).cell().at(), at);
          if (now.compareTo(nearest) < 0) {
            best = cell;
            nearest = now;
          }

          long reference = best >= from ? best : from;
          if (beyond(at(cell).cell().at(), at(reference).cell().at(), at, nearest)) {
            break;
          }
        }
      }
      next = best;
    }

    /// Whether every cell of a run from a cell on, all after a reference cell of the run, lies
    /// farther from the station than the nearest distance found. Along a run x and z each move one
    /// way, so the Manhattan distance `m` of a later cell from the reference is never less than
    /// this cell's, and its distance from the station is at least `m / sqrt(2)` less that of the
    /// reference; when `m * m` is above `4 * (r + d)`, with `r` and `d` the squared distances of
    /// the reference and of the nearest, that is above the nearest distance.
    private static boolean beyond(
        Position cell, Position reference, Position station, BigInteger nearest) {
      BigInteger apart =
          BigInteger.valueOf(cell.x())
              .subtract(BigInteger.valueOf(reference.x()))
              .abs()
              .add(BigInteger.valueOf(cell.z()).subtract(BigInteger.valueOf(reference.z())).abs());
      BigInteger bound = distance(reference, station).add(nearest).shiftLeft(2);
      return apart.multiply(apart).compareTo(bound) > 0;
    }

    /// The cells of the current station's stretch, which is not the last.
    List<Path.Cell> stretch() {
      var cells = new ArrayList<Path.Cell>();
      cells.add(here().cell());
      for (long cell = here + 1; cell < next; cell++) {
        cells.add(at(cell).cell());
      }
      return cells;
    }

    /// The cells from the current station's cell to the end of the line.
    List<Path.Cell> rest() {
      var cells = new ArrayList<Path.Cell>();
      for (long cell = here; load(cell); cell++) {
        cells.add(at(cell).cell());
      }
      return cells;
    }

    /// Reads the line up to the cell of an index, and says whether it has one.
    private boolean load(long cell) {
      while (base + held.size() <= cell && source.hasNext()) {
        held.add(source.next());
      }
      return base + held.size() > cell;
    }

    private LineCell at(long cell) {
      return held.get(Math.toIntExact(cell - base));
    }

    /// Lets go of the cells before an index, a block at a time so that each is moved once.
    private void drop(long before) {
      int passed = Math.toIntExact(before - base);
      if (passed > 0 && passed >= held.size() / 2) {
        held.subList(0, passed).clear();
        base = before;
      }
    }
  }
}
