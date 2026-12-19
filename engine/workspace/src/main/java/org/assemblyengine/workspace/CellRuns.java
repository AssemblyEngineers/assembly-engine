package org.assemblyengine.workspace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorResult.Cell;
import org.assemblyengine.engine.editor.EditorResult.Role;

/// Converts an element's precomposition cells into maximal runs along X.
public final class CellRuns {
  private static final Comparator<Cell> ORDER =
      Comparator.comparingLong(Cell::y).thenComparingLong(Cell::z).thenComparingLong(Cell::x);

  private CellRuns() {}

  /// Sorts the cells by Y, Z and X and joins adjacent cells with the same action and block.
  static List<Run> of(List<Cell> cells) {
    List<Cell> sorted = cells.stream().sorted(ORDER).toList();
    var runs = new ArrayList<Run>();
    for (Cell cell : sorted) {
      if (!runs.isEmpty() && runs.getLast().continuesWith(cell)) {
        Run previous = runs.removeLast();
        runs.add(previous.extend());
      } else {
        runs.add(
            new Run(cell.x(), cell.y(), cell.z(), 1, cell.role(), cell.block(), cell.takenBy()));
      }
    }
    return List.copyOf(runs);
  }

  /// A contiguous sequence of cells with one action, block and taking element, if any.
  public record Run(
      long x,
      long y,
      long z,
      long length,
      Role role,
      Optional<String> block,
      Optional<String> takenBy) {
    /// A run no later element takes.
    public Run(long x, long y, long z, long length, Role role, Optional<String> block) {
      this(x, y, z, length, role, block, Optional.empty());
    }

    /// Checks adjacency without wrapping the coordinate at the edge of its range.
    private boolean continuesWith(Cell cell) {
      return y == cell.y()
          && z == cell.z()
          && role == cell.role()
          && block.equals(cell.block())
          && takenBy.equals(cell.takenBy())
          && x <= Long.MAX_VALUE - length
          && x + length == cell.x();
    }

    private Run extend() {
      return new Run(x, y, z, length + 1, role, block, takenBy);
    }
  }
}
