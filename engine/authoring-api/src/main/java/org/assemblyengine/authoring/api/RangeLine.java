package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Where the numbers of a tool's range lie: the cell of each station in order, so that a client can
/// turn a place a person clicks into the number to send to [Session#range]. The station of the cell
/// at index `i`, counted from 0, is `start + i`. A line may cross itself, so a cell can have
/// several stations. Heights may differ by any amount from one cell to the next, since a client
/// looks for a place on the line and does not follow it.
///
/// Take the cells from the path itself, at offset 0. The cells of a line beside it can jump at a
/// corner of a segmented path, and a line with such a jump is refused. At offset 3, the segmented
/// path (0, 0), (10, 0), (10, 10) in x and z goes from (10, 3) to (7, 0).
///
/// A tool whose range follows more than [#MAX_CELLS] cells leaves the line out. A line cut short
/// would make its far end look like the end of what it follows.
///
/// @param range the name of the declared [ToolRange]
/// @param start the station of the first cell
/// @param cells the cell of each station in order, at least one
/// @since 0.2.5
public record RangeLine(Name range, long start, List<Position> cells) {
  /// The most cells that the lines of one [State] have together.
  public static final int MAX_CELLS = 65_536;

  /// The greatest distance of a cell from 0 on each axis.
  private static final long WORLD = 30_000_000;

  /// Copies the cells in order and checks them.
  ///
  /// @throws NullPointerException when the name, the list or a cell is null
  /// @throws IllegalArgumentException when there is no cell or more than [#MAX_CELLS], the station
  ///   of the last does not fit a `long`, a coordinate lies beyond 30,000,000 from 0, or two cells
  ///   in a row are one cell or differ by more than 1 in x or in z
  public RangeLine {
    Objects.requireNonNull(range, "a range line needs its range");
    cells = List.copyOf(Objects.requireNonNull(cells, "a range line needs its cells"));
    if (cells.isEmpty() || cells.size() > MAX_CELLS) {
      throw new IllegalArgumentException(
          "a range line has 1 to " + MAX_CELLS + " cells, not " + cells.size());
    }
    if (start > Long.MAX_VALUE - (cells.size() - 1)) {
      throw new IllegalArgumentException("the station of the last cell does not fit a long");
    }

    // The bound of the world comes first, so that the difference of two cells cannot overflow.
    for (int index = 0; index < cells.size(); index++) {
      Position cell = cells.get(index);
      if (outside(cell.x()) || outside(cell.y()) || outside(cell.z())) {
        throw new IllegalArgumentException(cell + " lies beyond the world");
      }
      if (index > 0 && !follows(cells.get(index - 1), cell)) {
        throw new IllegalArgumentException(
            "a range line cannot go from " + cells.get(index - 1) + " to " + cell);
      }
    }
  }

  private static boolean outside(long value) {
    return value < -WORLD || value > WORLD;
  }

  /// Whether a cell can come next after another: it is another cell, at most 1 away in x and in z.
  private static boolean follows(Position before, Position after) {
    return !before.equals(after)
        && Math.abs(after.x() - before.x()) <= 1
        && Math.abs(after.z() - before.z()) <= 1;
  }
}
