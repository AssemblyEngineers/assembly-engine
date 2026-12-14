package org.assemblyengine.extension.api.space.lines;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// The lines of a path at every whole offset from one to another, and the holes they leave in plan.
///
/// A column is a cell's x and z. A line column holds a cell of a line. A column that is not one is
/// open when it lies farther than the reach, the greater of 1 and half the number of lines rounded
/// down, from every line column, along x and along z alike. A hole is a column that is not a line
/// column and that no walk of face steps through such columns joins to an open one; holes joined by
/// such steps are one group, and a group is closed in by line columns alone.
///
/// A band is read inside a window in plan, and holds only the cells of its lines inside it, so a
/// search near the cells a caller lays holds no more than those cells and their neighbors, however
/// long the path. A walk that reaches a column whose reach passes the window's edge cannot tell
/// what lies past it, so the window is widened and the lines read again until each walk is settled.
/// No grid of the box of the lines is ever made: what is held is the line cells inside the window
/// and the columns a walk has visited, each within the reach of a line column or next to one.
public final class Band {
  /// The greatest size of an offset a band takes, whatever the path's laying.
  public static final long BOUND = 1L << 25;

  private final Path path;
  private final long from;
  private final long to;
  private final long reach;
  private final Window core;
  private long margin;
  private Window window;
  private Map<Position, Long> cells = new LinkedHashMap<>();
  private Map<Column, Path.BandCell> keys = new LinkedHashMap<>();
  private final Map<Column, Group> found = new LinkedHashMap<>();
  private final Set<Column> open = new LinkedHashSet<>();

  /// A column: a cell's place in plan.
  private record Column(long x, long z) {
    /// The columns that share a face with this one and whose x and z a `long` holds.
    List<Column> beside() {
      return Stream.of(moved(1, 0), moved(-1, 0), moved(0, 1), moved(0, -1))
          .flatMap(Optional::stream)
          .toList();
    }

    /// The column moved along x and z, none when a `long` cannot hold where it lands.
    Optional<Column> moved(long dx, long dz) {
      return fits(x, dx) && fits(z, dz)
          ? Optional.of(new Column(x + dx, z + dz))
          : Optional.empty();
    }

    /// Whether the column lies at the edge of what a `long` holds, along x or along z. No line
    /// column lies past that edge, so the columns past it are open, and a column at the edge that
    /// is not a line column is joined to them.
    boolean atEdge() {
      return x == Long.MIN_VALUE
          || x == Long.MAX_VALUE
          || z == Long.MIN_VALUE
          || z == Long.MAX_VALUE;
    }
  }

  /// How a walk through the columns that are not line columns ended.
  private enum Ending {
    /// It met an open column, so no column it visited is a hole.
    OPEN,
    /// It ran out of columns, each judged inside the window, so it found a group of holes.
    CLOSED,
    /// It ran out of columns, passing over one whose reach the window does not hold.
    UNSETTLED
  }

  /// The order of columns in plan: by z, then x.
  private static Comparator<Column> plan() {
    return Comparator.comparingLong(Column::z).thenComparingLong(Column::x);
  }

  /// The order a column takes its key in: the offset of least size, the negative of two of one
  /// size, then the lowest y.
  private static Comparator<Path.BandCell> keyOrder() {
    return Comparator.<Path.BandCell>comparingLong(cell -> Math.abs(cell.across()))
        .thenComparingLong(Path.BandCell::across)
        .thenComparingLong(cell -> cell.at().y());
  }

  /// A box in plan, both ends included.
  private record Window(long minX, long maxX, long minZ, long maxZ) {
    /// The box of every column.
    static Window whole() {
      return new Window(Long.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    boolean holds(long x, long z) {
      return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    /// Whether every column within a distance of a column lies inside, counting a side at the edge
    /// of what a `long` holds as holding all past it, since no column lies there.
    boolean holdsAround(Column column, long distance) {
      return (minX == Long.MIN_VALUE || column.x() >= saturated(minX, distance))
          && (maxX == Long.MAX_VALUE || column.x() <= saturated(maxX, -distance))
          && (minZ == Long.MIN_VALUE || column.z() >= saturated(minZ, distance))
          && (maxZ == Long.MAX_VALUE || column.z() <= saturated(maxZ, -distance));
    }

    /// The box grown by a margin on every side, held to what a `long` holds.
    Window grown(long by) {
      return new Window(
          saturated(minX, -by), saturated(maxX, by), saturated(minZ, -by), saturated(maxZ, by));
    }
  }

  /// A group of holes, each with its offset and its y.
  public static final class Group {
    private final List<Path.BandCell> holes;
    private final Set<Column> columns;

    private Group(List<Path.BandCell> holes, Set<Column> columns) {
      this.holes = List.copyOf(holes);
      this.columns = Collections.unmodifiableSet(columns);
    }

    /// The holes of the group, in ascending order of z, then x.
    ///
    /// @return the holes, unmodifiable
    public List<Path.BandCell> holes() {
      return holes;
    }

    /// Whether a column is one of the group's.
    ///
    /// @param x the column's x
    /// @param z the column's z
    /// @return whether the group holds the column
    public boolean holds(long x, long z) {
      return columns.contains(new Column(x, z));
    }
  }

  /// A band whose lines are read inside a box grown by a margin.
  private Band(Path path, long from, long to, Window core, long margin) {
    this.path = path;
    this.from = from;
    this.to = to;
    this.reach = Math.max(1, (to - from + 1) / 2);
    this.core = core;
    this.margin = margin;
    this.window = core.grown(margin);
    read();
  }

  /// The cells of the band of a path from one offset to another, its lines read whole: each cell of
  /// a line with the offset of least size of the lines it is on, the negative of two of one size,
  /// and each hole with its offset and its y, in ascending order of y, then z, then x.
  ///
  /// @param path the path
  /// @param from the lowest offset, at or below `to`
  /// @param to the highest offset
  /// @return the cells, unmodifiable
  /// @throws IllegalArgumentException when the offsets are refused or a line cannot be laid, before
  ///   any line is laid
  public static List<Path.BandCell> cells(Path path, long from, long to) {
    check(path, from, to);
    var band = new Band(path, from, to, Window.whole(), 0);
    var all = new ArrayList<Path.BandCell>(band.cells.size());
    band.cells.forEach((at, across) -> all.add(new Path.BandCell(at, across)));
    band.groups().forEach(group -> all.addAll(group.holes()));

    all.sort(Comparator.comparing(Path.BandCell::at));
    return List.copyOf(all);
  }

  /// The band of a path from one offset to another, read first inside a box in plan grown by the
  /// reach and one more column, and wider where a walk needs it.
  ///
  /// @param path the path
  /// @param from the lowest offset, at or below `to`
  /// @param to the highest offset
  /// @param box the box whose x and z bound the first window
  /// @return the band
  /// @throws IllegalArgumentException when the offsets are refused or a line cannot be laid, before
  ///   any line is laid
  public static Band near(Path path, long from, long to, Box box) {
    check(path, from, to);
    long reach = Math.max(1, (to - from + 1) / 2);
    var core = new Window(box.min().x(), box.max().x(), box.min().z(), box.max().z());
    return new Band(path, from, to, core, reach + 1);
  }

  /// Refuses offsets out of order or past the bound, and a path that cannot be laid at one of them,
  /// before any line is laid, so a band too wide for its path holds none of its lines.
  private static void check(Path path, long from, long to) {
    if (from > to) {
      throw new IllegalArgumentException("a band runs from " + from + " up to " + to);
    }

    if (from < -BOUND || to > BOUND) {
      throw new IllegalArgumentException("a band's offsets lie within " + BOUND + " of 0");
    }

    switch (path.laying()) {
      case SEGMENTED -> {
        // A cell of a segment at an offset has the coordinates of the segment's cell, the offset
        // added to or taken from one of them. So where one does not fit a `long` at an offset, it
        // does not at any offset beyond it on the same side, and the outermost two decide.
        SegmentedLine.check(path.corners(), from);
        SegmentedLine.check(path.corners(), to);
      }
      case WALKED -> CurvedLine.refuseUnfit(path.corners(), path.radii(), from, to);
    }
  }

  /// Every group of holes that shares a face with a line column inside the band's first box, every
  /// group for a band read whole, in the order in plan of the first column beside such a line
  /// column that each holds.
  ///
  /// @return the groups
  public List<Group> groups() {
    var starts = new TreeSet<Column>(plan());
    List<Column> lines =
        keys.keySet().stream().filter(line -> core.holds(line.x(), line.z())).toList();
    for (Column line : lines) {
      for (Column next : line.beside()) {
        if (!keys.containsKey(next)) {
          starts.add(next);
        }
      }
    }

    var groups = new ArrayList<Group>();
    var seen = new LinkedHashSet<Group>();
    for (Column start : starts) {
      group(start).filter(seen::add).ifPresent(groups::add);
    }
    return groups;
  }

  /// The group of holes that holds a column, none when the column is a line column or no hole.
  ///
  /// @param x the column's x
  /// @param z the column's z
  /// @return the group
  public Optional<Group> holes(long x, long z) {
    var column = new Column(x, z);
    while (!window.holdsAround(column, 1)) {
      widen();
    }

    return keys.containsKey(column) ? Optional.empty() : group(column);
  }

  /// Reads the cells of each line inside the window, each with the offset of least size among the
  /// lines it is on, and the key of each line column.
  private void read() {
    cells = new LinkedHashMap<>();
    for (long across = from; across <= to; across++) {
      long offset = across;
      if (path.laying() == Path.Laying.SEGMENTED) {
        // A segmented line's cells inside the window are worked out from its segments, so a read
        // costs its segments and the cells it keeps, however long a segment is.
        SegmentedLine.within(
            path.corners(),
            across,
            window.minX(),
            window.maxX(),
            window.minZ(),
            window.maxZ(),
            at -> cells.merge(at, offset, Band::nearer));
        continue;
      }

      Iterator<LineCell> line = CurvedLine.cursor(path.corners(), path.radii(), across);
      while (line.hasNext()) {
        Position at = line.next().cell().at();
        if (window.holds(at.x(), at.z())) {
          cells.merge(at, across, Band::nearer);
        }
      }
    }

    keys = new LinkedHashMap<>();
    Comparator<Path.BandCell> order = keyOrder();
    cells.forEach((at, across) ->
        keys.merge(
            new Column(at.x(), at.z()),
            new Path.BandCell(at, across),
            (was, now) -> order.compare(now, was) < 0 ? now : was));
  }

  /// Of two offsets, the one of lesser size, the negative of two of one size.
  private static long nearer(long a, long b) {
    if (Math.abs(a) != Math.abs(b)) {
      return Math.abs(a) < Math.abs(b) ? a : b;
    }
    return Math.min(a, b);
  }

  /// Reads the lines again inside a window grown on every side by twice its margin and the reach.
  private void widen() {
    margin = saturated(saturated(margin, margin), reach + 1);
    window = core.grown(margin);
    read();
  }

  /// The group of holes that holds a column that is not a line column, none when it is no hole. A
  /// walk through the columns that are not line columns stops at the first open column; one that
  /// reaches a column whose reach passes the window's edge is taken again in a wider window, unless
  /// it meets an open column elsewhere.
  private Optional<Group> group(Column start) {
    Group known = found.get(start);
    if (known != null || open.contains(start)) {
      return Optional.ofNullable(known);
    }

    // The window grows until it reaches the edges of what a `long` holds, where every walk is
    // settled, so this ends.
    while (true) {
      Walk walk = walk(start);
      switch (walk.ending()) {
        case OPEN -> {
          open.addAll(walk.visited());
          return Optional.empty();
        }
        case CLOSED -> {
          Group group = keyed(walk.visited());
          walk.visited().forEach(column -> found.put(column, group));
          return Optional.of(group);
        }
        case UNSETTLED -> widen();
      }
    }
  }

  /// What a walk from a column visited, and how it ended.
  private record Walk(Set<Column> visited, Ending ending) {}

  /// Walks from a column through the columns that are not line columns, until it meets an open
  /// column, or a column at the edge of what a `long` holds, which is joined to one, or runs out of
  /// columns, passing over each column whose reach the window does not hold.
  private Walk walk(Column start) {
    var visited = new LinkedHashSet<Column>(List.of(start));
    var queue = new ArrayDeque<Column>(List.of(start));
    boolean settled = true;
    while (!queue.isEmpty()) {
      Column column = queue.removeFirst();
      if (open.contains(column) || column.atEdge()) {
        return new Walk(visited, Ending.OPEN);
      }
      if (!window.holdsAround(column, reach)) {
        settled = false;
        continue;
      }

      if (!near(column)) {
        return new Walk(visited, Ending.OPEN);
      }
      for (Column next : column.beside()) {
        if (!keys.containsKey(next) && visited.add(next)) {
          queue.addLast(next);
        }
      }
    }

    return new Walk(visited, settled ? Ending.CLOSED : Ending.UNSETTLED);
  }

  /// Whether a line column lies within the reach of a column along x and along z, looked for ring
  /// by ring outward, so a column next to a line is answered at once. A column past what a `long`
  /// holds is none.
  private boolean near(Column column) {
    for (long ring = 1; ring <= reach; ring++) {
      for (long d = -ring; d <= ring; d++) {
        boolean side =
            lineAt(column, d, -ring)
                || lineAt(column, d, ring)
                || lineAt(column, -ring, d)
                || lineAt(column, ring, d);
        if (side) {
          return true;
        }
      }
    }
    return false;
  }

  /// Whether the column a column moved along x and z lands on is a line column, false when a `long`
  /// cannot hold it.
  private boolean lineAt(Column column, long dx, long dz) {
    return column.moved(dx, dz).filter(keys::containsKey).isPresent();
  }

  /// The holes of a group with their keys, round by round: in each round every column without a key
  /// that shares a face with a line column or a column keyed in a round before takes the first of
  /// their keys.
  private Group keyed(Set<Column> group) {
    var taken = new TreeMap<Column, Path.BandCell>(plan());
    List<Column> round =
        group.stream().filter(column -> firstKeyBeside(column, taken).isPresent()).toList();
    while (!round.isEmpty()) {
      var keyed = new LinkedHashMap<Column, Path.BandCell>();
      round.forEach(column -> keyed.put(column, firstKeyBeside(column, taken).orElseThrow()));
      taken.putAll(keyed);

      var next = new TreeSet<Column>(plan());
      for (Column column : round) {
        for (Column beside : column.beside()) {
          if (group.contains(beside) && !taken.containsKey(beside)) {
            next.add(beside);
          }
        }
      }
      round = List.copyOf(next);
    }

    var holes = new ArrayList<Path.BandCell>();
    taken.forEach((column, key) -> holes.add(hole(column, key)));
    return new Group(holes, group);
  }

  /// The hole of a column at the y of its key, with its key's offset.
  private static Path.BandCell hole(Column column, Path.BandCell key) {
    return new Path.BandCell(new Position(column.x(), key.at().y(), column.z()), key.across());
  }

  /// The first in the key order of the keys of the line columns and keyed holes beside a column.
  private Optional<Path.BandCell> firstKeyBeside(Column column, Map<Column, Path.BandCell> taken) {
    Optional<Path.BandCell> best = Optional.empty();
    Comparator<Path.BandCell> order = keyOrder();
    for (Column beside : column.beside()) {
      Path.BandCell key = keys.containsKey(beside) ? keys.get(beside) : taken.get(beside);
      if (key != null && best.map(b -> order.compare(key, b) < 0).orElse(true)) {
        best = Optional.of(key);
      }
    }
    return best;
  }

  /// Whether a `long` holds a coordinate moved by an amount.
  private static boolean fits(long value, long by) {
    return saturated(value, by) == value + by;
  }

  /// A coordinate moved by an amount, held to what a `long` holds.
  private static long saturated(long value, long by) {
    long sum = value + by;
    if (((value ^ sum) & (by ^ sum)) < 0) {
      return value < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
    }
    return sum;
  }
}
