package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.CellSource;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// The cells of the request of an apply receipt, kept in about 32 bytes each so that the cells of a
/// rollback receipt's request can be checked against them as they are read, without holding a
/// second request. A cell is its position, as three longs, and the numbers of its two contents in a
/// palette, so the memory is that of the cells and of each distinct content once.
final class CellIndex {
  private final String receipt;
  private final TransactionRequest.Outline outline;
  private final Map<Content, Integer> palette = new LinkedHashMap<>();
  // The content each number of the palette stands for.
  private final List<Content> contents = new ArrayList<>();
  private final long[] positions;
  private final int[] expects;
  private final int[] writes;
  private final WaterWrites runningWater;
  private final Set<String> overThemselves = new LinkedHashSet<>();
  private int held;

  /// Indexes a request with ordinary expectations.
  CellIndex(String receipt, CellSource request, long cellCount) {
    this(receipt, request, cellCount, WaterWrites.NONE);
  }

  /// Reads the cells of the request of the receipt, which the reader counted `cellCount` cells in.
  CellIndex(String receipt, CellSource request, long cellCount, WaterWrites runningWater) {
    this.receipt = receipt;
    this.runningWater = runningWater;
    // A request of more cells than an array holds is not one that a file of bytes holds.
    int capacity = Math.toIntExact(cellCount);
    positions = new long[3 * capacity];
    expects = new int[capacity];
    writes = new int[capacity];

    outline = request.walk(this::add);

    if (held != capacity) {
      throw changed("a request of " + held + " cells is not the " + capacity + " counted");
    }
  }

  private static EngineFault changed(String reason) {
    return new EngineFault("receipt-request-unchanged-since-read", reason);
  }

  /// Keeps the position of a cell and the numbers of its contents.
  private void add(Cell cell) {
    if (held == expects.length) {
      throw changed("a request has more cells than the " + expects.length + " counted");
    }

    Position at = cell.at();
    positions[3 * held] = at.x();
    positions[3 * held + 1] = at.y();
    positions[3 * held + 2] = at.z();
    if (RequestMasks.isOverItself(cell)) {
      overThemselves.add(cell.write().block());
    }
    expects[held] = number(cell.expect());
    writes[held] = number(cell.write());
    held++;
  }

  /// The place of a content in the palette, which it joins if it is new.
  private int number(Content content) {
    return palette.computeIfAbsent(
        content,
        added -> {
          contents.add(added);
          return palette.size();
        });
  }

  /// The first rule the `left` of the rollback receipt breaks against the request in this index, or
  /// none: each member a cell of the request, once and in ascending order, and each unit of the
  /// request held whole or not at all. A refusal is found at the rollback receipt and names the
  /// receipt of this index.
  Optional<Refusal> checkLeft(String rollbackReceipt, List<RollbackOutcome.LeftCell> left) {
    if (left.isEmpty()) {
      return Optional.empty();
    }

    var positions = new LinkedHashSet<Position>();
    Position previous = null;
    for (RollbackOutcome.LeftCell cell : left) {
      var at = new Position(cell.x(), cell.y(), cell.z());
      if (previous != null && !ReceiptScan.ascends(previous, at)) {
        return broken(rollbackReceipt, "left is not in ascending order of y, then z, then x");
      }

      positions.add(at);
      previous = at;
    }

    boolean[] leftCells = leftCells(positions);
    int matched = 0;
    for (boolean isLeft : leftCells) {
      matched += isLeft ? 1 : 0;
    }

    if (matched != positions.size()) {
      return broken(
          rollbackReceipt, "left holds a position that is no cell of " + requestOfReceipt());
    }

    int start = 0;
    for (int size : outline.unitSizes()) {
      boolean first = leftCells[start];
      for (int cell = start; cell < start + size; cell++) {
        if (leftCells[cell] != first) {
          return broken(rollbackReceipt, "left holds part of a unit of " + requestOfReceipt());
        }
      }

      start += size;
    }

    return Optional.empty();
  }

  /// Which cells of the request, by their place in it, are at one of the positions.
  private boolean[] leftCells(Set<Position> positions) {
    var cells = new boolean[held];
    for (int cell = 0; cell < held; cell++) {
      cells[cell] =
          positions.contains(
              new Position(
                  this.positions[3 * cell],
                  this.positions[3 * cell + 1],
                  this.positions[3 * cell + 2]));
    }

    return cells;
  }

  /// The first rule a rollback receipt with no request breaks against the request in this index, or
  /// none: it leaves every cell of the request, in the request's dimension.
  Optional<Refusal> checkUnsent(
      String rollbackReceipt, String dimension, List<RollbackOutcome.LeftCell> left) {
    if (left.size() != held) {
      return broken(
          rollbackReceipt,
          "it has no request, and left does not hold every cell of " + requestOfReceipt());
    }

    return dimension.equals(outline.dimension())
        ? Optional.empty()
        : broken(
            rollbackReceipt,
            "dimension is not the dimension of " + receipt + ", the receipt it rolls back");
  }

  /// The number of units of the request in this index.
  int unitCount() {
    return outline.unitSizes().size();
  }

  /// The first rule the request of the rollback receipt breaks against the request in this index,
  /// or none: that it has a cell to send, its dimension, its masks, which may add the properties
  /// that [RollbackRequest#follow] takes (they need block pack data a reader lacks), its units and
  /// the positions of its cells, and then its first cell whose `expect` or `write` is not the
  /// other's swapped, allowing as the expectation what a rollback may read in place of the apply's
  /// write: running water for a marked air write, turned soil or recalculated leaf distance. The
  /// units are those of the request in the order given, which is the order a rollback sends them,
  /// each with its cells in reverse order. The cells of the rollback are checked as they come, each
  /// against the next cell of the request of this index in that order that `left` does not hold,
  /// and none is kept. `checkLeft` has accepted `left`, and `order` is every position of the
  /// request's units once. A refusal is found at the rollback receipt and names the receipt of this
  /// index.
  Optional<Refusal> check(
      String rollbackReceipt,
      CellSource rollback,
      List<RollbackOutcome.LeftCell> left,
      List<Integer> order) {
    if (!left.isEmpty() && left.size() == held) {
      return broken(
          rollbackReceipt, "it has a request, and left holds every cell of " + requestOfReceipt());
    }

    var positionsLeft = new LinkedHashSet<Position>();
    for (RollbackOutcome.LeftCell cell : left) {
      positionsLeft.add(new Position(cell.x(), cell.y(), cell.z()));
    }

    boolean[] leftCells = leftCells(positionsLeft);
    var cells = new Rollback(sequence(leftCells, order));
    TransactionRequest.Outline sent = rollback.walk(cells);
    String of = requestOfReceipt();

    if (!sent.dimension().equals(outline.dimension())) {
      return broken(
          rollbackReceipt,
          "dimension is not the dimension of " + receipt + ", the receipt it rolls back");
    }

    var reopened = new LinkedHashSet<>(overThemselves);
    reopened.removeAll(cells.overThemselves);
    if (!RollbackRequest.follow(sent.masks(), outline.masks(), overThemselves, reopened)) {
      return broken(rollbackReceipt, "masks are not the masks of " + of);
    }
    // The units in the order given, each with its cells in reverse order, are the cells in a
    // sequence this index works out, so the sizes of the units say whether the units are those,
    // and the positions of the cells whether the cells are.
    boolean sameUnits = keptUnitSizes(leftCells, order).equals(sent.unitSizes());
    if (!sameUnits || cells.seen != held - left.size() || cells.positionDiffers) {
      return broken(
          rollbackReceipt, "units are not the units of " + of + " in the order a rollback sends");
    }

    if (cells.referenced && cells.substituted) {
      return broken(rollbackReceipt, "a cell's expect is not the write of its cell in " + of);
    }
    if (!cells.contentBroken) {
      return Optional.empty();
    }

    return cells.expectBroken
        ? broken(rollbackReceipt, "a cell's expect is not the write of its cell in " + of)
        : broken(rollbackReceipt, "a cell's write is not the expect of its cell in " + of);
  }

  private String requestOfReceipt() {
    return "the request of " + receipt;
  }

  /// The sizes of the units of the request whose first cell is not left, in the order given.
  /// `checkLeft` has accepted the cells left, so a unit is left whole or not at all.
  private List<Integer> keptUnitSizes(boolean[] leftCells, List<Integer> order) {
    List<Integer> sizes = outline.unitSizes();
    int[] starts = starts(sizes);
    var kept = new ArrayList<Integer>();
    for (int unit : order) {
      if (!leftCells[starts[unit]]) {
        kept.add(sizes.get(unit));
      }
    }

    return kept;
  }

  /// The place in the request of the cells a rollback sends, in the order it sends them: the units
  /// in the order given that `leftCells` does not hold, each from its last cell to its first.
  private int[] sequence(boolean[] leftCells, List<Integer> order) {
    List<Integer> sizes = outline.unitSizes();
    int[] starts = starts(sizes);
    int[] sequence = new int[kept(leftCells)];
    int next = 0;
    for (int unit : order) {
      int start = starts[unit];
      if (!leftCells[start]) {
        for (int cell = start + sizes.get(unit) - 1; cell >= start; cell--) {
          sequence[next++] = cell;
        }
      }
    }

    return sequence;
  }

  /// How many cells of the request are not left.
  private static int kept(boolean[] leftCells) {
    int kept = 0;
    for (boolean isLeft : leftCells) {
      kept += isLeft ? 0 : 1;
    }

    return kept;
  }

  /// The place in the request of the first cell of each unit.
  private static int[] starts(List<Integer> sizes) {
    int[] starts = new int[sizes.size()];
    int start = 0;
    for (int unit = 0; unit < starts.length; unit++) {
      starts[unit] = start;
      start += sizes.get(unit);
    }

    return starts;
  }

  private static Optional<Refusal> broken(String rollbackReceipt, String reason) {
    return Optional.of(ReceiptReading.disagreement(rollbackReceipt, reason));
  }

  /// Checks the cells of a rollback request as they are given, remembering what they break.
  private final class Rollback implements Consumer<Cell> {
    private final String originalId = TransactionState.idOf(outline.key());
    private final int[] sequence;
    private final Set<String> overThemselves = new LinkedHashSet<>();
    private int seen;
    private boolean positionDiffers;
    private boolean contentBroken;
    private boolean expectBroken;
    private boolean referenced;
    private boolean substituted;

    /// `sequence` gives the place in the request of the cell each cell of the rollback must undo.
    Rollback(int[] sequence) {
      this.sequence = sequence;
    }

    @Override
    public void accept(Cell cell) {
      int named = seen < sequence.length ? sequence[seen] : -1;
      seen++;
      if (RequestMasks.isOverItself(cell)) {
        overThemselves.add(cell.write().block());
      }

      if (named < 0) {
        positionDiffers = true;
        return;
      }

      Position at = cell.at();
      positionDiffers |=
          positions[3 * named] != at.x()
              || positions[3 * named + 1] != at.y()
              || positions[3 * named + 2] != at.z();
      // Only the first cell that breaks a rule is reported, and its expect before its write.
      if (contentBroken) {
        return;
      }

      boolean exact = isContent(cell.expect(), writes[named]);
      boolean expectDiffers;
      if (cell.runningWaterOf().isPresent()) {
        referenced = true;
        expectDiffers =
            !cell.runningWaterOf().get().equals(originalId)
                || !Cell.airOrRunningWater(cell.expect())
                || !exact;
      } else {
        substituted |= !exact;
        expectDiffers = !exact && !admitsRead(cell.expect(), named);
      }
      if (expectDiffers || !isContent(cell.write(), expects[named])) {
        contentBroken = true;
        expectBroken = expectDiffers;
      }
    }

    /// Whether a rollback may have read the content in place of what the apply wrote in the cell.
    private boolean admitsRead(Content expect, int cell) {
      return (runningWater.contains(cell) && ContentEquality.admitsWater(expect, WriteCell.AIR))
          || ContentEquality.gameChange(expect, contents.get(writes[cell]))
              != ContentEquality.GameChange.NONE;
    }

    /// Whether the content is the one with this number in the palette, and so equals the content
    /// that the number stands for.
    private boolean isContent(Content content, int number) {
      Integer found = palette.get(content);
      return found != null && found == number;
    }
  }
}
