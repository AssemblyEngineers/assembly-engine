package org.assemblyengine.extension.api.space.lines;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.LongUnaryOperator;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// The cells of a segmented path: for each segment from one corner to the next and each of its
/// cells, the cell moved across toward the segment's right, facing the way the segment faces,
/// leaving out a cell at the place of the cell before it. Each cell is of the corner its segment
/// ends at.
public final class SegmentedLine {
  private SegmentedLine() {}

  /// The cells of a segmented path at an offset.
  ///
  /// @param corners the corners, at least two
  /// @param across the offset to the right of each segment
  /// @return the cells in order, unmodifiable
  /// @throws IllegalArgumentException when a cell does not fit a `long` or the cells do not fit a
  ///   list
  public static List<Path.Cell> cells(List<Position> corners, long across) {
    var cells = new ArrayList<Path.Cell>();
    cursor(corners, across).forEachRemaining(cell -> cells.add(cell.cell()));
    return Collections.unmodifiableList(cells);
  }

  /// The cells of a segmented path at an offset, read one at a time, each with the corner it is of.
  ///
  /// @param corners the corners, at least two
  /// @param across the offset to the right of each segment
  /// @return the cells in order
  /// @throws IllegalArgumentException when a segment has more cells than a list holds, or, by the
  ///   read that reaches it, when a cell does not fit a `long`
  public static Iterator<LineCell> cursor(List<Position> corners, long across) {
    for (int s = 0; s + 1 < corners.size(); s++) {
      new Segment(corners.get(s), corners.get(s + 1)).length();
    }

    return new Cursor(corners, across);
  }

  /// Gives each cell of a segmented path at an offset whose x and z lie in a box in plan, both ends
  /// included, once or more, in no set order. The cells are the same as [#cursor(List, long)]
  /// reads, and a cell that does not fit a `long` is refused the same way, but no cell outside the
  /// box is worked out. Along a segment a cell's x moves one way only, and so does its z, so the
  /// cells inside the box are those of one range of steps, which a search by halves finds. The cost
  /// is the number of segments, times the steps of that search, plus the cells inside.
  ///
  /// @param corners the corners, at least two
  /// @param across the offset to the right of each segment
  /// @param minX the least x of the box
  /// @param maxX the greatest x of the box
  /// @param minZ the least z of the box
  /// @param maxZ the greatest z of the box
  /// @param sink what takes each cell
  /// @throws IllegalArgumentException when a segment has more cells than a list holds, or a cell
  ///   does not fit a `long`
  static void within(
      List<Position> corners,
      long across,
      long minX,
      long maxX,
      long minZ,
      long maxZ,
      Consumer<Position> sink) {
    check(corners, across);

    for (int s = 0; s + 1 < corners.size(); s++) {
      var span = new Segment(corners.get(s), corners.get(s + 1));
      long n = span.length();
      long[] steps = new long[] {0, n};
      steps = narrowed(steps, i -> span.cell(i, n, across).x(), minX, maxX);
      steps = narrowed(steps, i -> span.cell(i, n, across).z(), minZ, maxZ);
      for (long i = steps[0]; i <= steps[1]; i++) {
        sink.accept(span.cell(i, n, across));
      }
    }
  }

  /// Refuses a segmented path at an offset as [#within(List, long, long, long, long, long,
  /// Consumer)] does, without working out a cell but the first and the last of each segment.
  ///
  /// @param corners the corners, at least two
  /// @param across the offset to the right of each segment
  /// @throws IllegalArgumentException when a segment has more cells than a list holds, or a cell
  ///   does not fit a `long`
  static void check(List<Position> corners, long across) {
    for (int s = 0; s + 1 < corners.size(); s++) {
      new Segment(corners.get(s), corners.get(s + 1)).length();
    }

    for (int s = 0; s + 1 < corners.size(); s++) {
      var span = new Segment(corners.get(s), corners.get(s + 1));
      long n = span.length();
      // A cell's coordinates move one way along a segment, so its first and last cells bound
      // them, and when both fit a `long` every cell does.
      try {
        span.cell(0, n, across);
        span.cell(n, n, across);
      } catch (ArithmeticException tooFar) {
        throw new IllegalArgumentException("a cell of the path does not fit a long", tooFar);
      }
    }
  }

  /// The steps of a range at which a coordinate that moves one way along them lies from one value
  /// to another, an empty range when it lies there at none.
  ///
  /// @param steps the first and the last step of the range
  /// @param coordinate the coordinate at a step
  private static long[] narrowed(long[] steps, LongUnaryOperator coordinate, long low, long high) {
    if (steps[0] > steps[1]) {
      return steps;
    }

    boolean rising = coordinate.applyAsLong(steps[0]) <= coordinate.applyAsLong(steps[1]);
    long start =
        firstFrom(
            steps[0],
            steps[1],
            i -> rising ? coordinate.applyAsLong(i) >= low : coordinate.applyAsLong(i) <= high);
    long end =
        firstFrom(
                steps[0],
                steps[1],
                i -> rising ? coordinate.applyAsLong(i) > high : coordinate.applyAsLong(i) < low)
            - 1;
    return new long[] {start, end};
  }

  /// The first step from one to another, both included, at which a test that once true stays true
  /// holds, and the step after the last when it holds at none.
  private static long firstFrom(long from, long to, LongPredicate test) {
    long low = from;
    long high = to + 1;
    while (low < high) {
      long middle = low + (high - low) / 2;
      if (test.test(middle)) {
        high = middle;
      } else {
        low = middle + 1;
      }
    }
    return low;
  }

  /// The cells of the segments in order, worked out as they are read.
  private static final class Cursor implements Iterator<LineCell> {
    private final List<Position> corners;
    private final long across;
    // The cell worked out and not yet read, at most one.
    private final ArrayDeque<LineCell> waiting = new ArrayDeque<>();
    private int segment;
    private long index;
    private Position last;
    private boolean started;

    private Cursor(List<Position> corners, long across) {
      this.corners = corners;
      this.across = across;
      this.last = corners.getFirst();
    }

    @Override
    public boolean hasNext() {
      while (waiting.isEmpty() && segment + 1 < corners.size()) {
        var span = new Segment(corners.get(segment), corners.get(segment + 1));
        long n = span.length();
        if (index > n) {
          segment++;
          index = 0;
          continue;
        }

        Position cell;
        try {
          cell = span.cell(index++, n, across);
        } catch (ArithmeticException tooFar) {
          throw new IllegalArgumentException("a cell of the path does not fit a long", tooFar);
        }

        if (!started || !last.equals(cell)) {
          started = true;
          last = cell;
          waiting.addLast(new LineCell(new Path.Cell(cell, span.facing()), segment + 1));
        }
      }

      return !waiting.isEmpty();
    }

    @Override
    public LineCell next() {
      if (!hasNext()) {
        throw new NoSuchElementException("the line has no cell left");
      }

      return waiting.removeFirst();
    }
  }

  /// One straight segment of a path, which runs from one corner to the next.
  private record Segment(Position from, Position to) {
    /// The number of steps `n`, the largest of the three differences in absolute value.
    long length() {
      long horizontal =
          Math.max(Math.abs(delta(from.x(), to.x())), Math.abs(delta(from.z(), to.z())));
      long n = Math.max(horizontal, Math.abs(delta(from.y(), to.y())));

      if (n >= Integer.MAX_VALUE) {
        throw new IllegalArgumentException("the path has more cells than a list holds");
      }

      return n;
    }

    /// The cell `i` steps along a segment of `n` steps, moved `across` toward its right.
    Position cell(long i, long n, long across) {
      long[] right = right();
      return new Position(
          Math.addExact(at(from.x(), to.x(), i, n), Math.multiplyExact(across, right[0])),
          at(from.y(), to.y(), i, n),
          Math.addExact(at(from.z(), to.z(), i, n), Math.multiplyExact(across, right[1])));
    }

    /// The side the segment faces: east or west when it runs at least as far in x as in z, else
    /// south or north.
    Side facing() {
      long dx = delta(from.x(), to.x());
      long dz = delta(from.z(), to.z());

      if (Math.abs(dx) >= Math.abs(dz)) {
        return dx >= 0 ? Side.EAST : Side.WEST;
      }

      return dz > 0 ? Side.SOUTH : Side.NORTH;
    }

    /// The x and the z of the direction a quarter turn clockwise from the one the segment faces.
    private long[] right() {
      return switch (facing()) {
        case EAST -> new long[] {0, 1};
        case SOUTH -> new long[] {-1, 0};
        case WEST -> new long[] {0, -1};
        case NORTH, UP, DOWN -> new long[] {1, 0};
      };
    }

    /// The coordinate `i` steps along, the nearest to the line with a half rounded up.
    private static long at(long start, long end, long i, long n) {
      if (n == 0) {
        return start;
      }

      long twice = Math.multiplyExact(2 * i, delta(start, end));
      return Math.addExact(start, Math.floorDiv(Math.addExact(twice, n), 2 * n));
    }

    private static long delta(long start, long end) {
      return Math.subtractExact(end, start);
    }
  }
}
