package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins the frame of a plan: the least and greatest coordinate of its cells on each axis, its
/// `confirm` cells among them, whatever order the cells come in.
class FrameTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  private static List<Cell> unit(long x, long y, long z) {
    return List.of(new Cell(new Position(x, y, z), AIR, STONE));
  }

  private static PlanReading.Confirm confirm(long x, long y, long z) {
    return new PlanReading.Confirm(new Position(x, y, z), STONE, "e");
  }

  @Test
  void aPlanWithoutCellsHasNoFrame() {
    assertEquals(Optional.empty(), Frame.of(List.of(), List.of(), List.of()));
    assertEquals(Optional.empty(), Frame.of(List.of(List.of()), List.of(), List.of()));
  }

  @Test
  void theFrameHoldsEveryCellWhateverTheOrderOfTheirHeights() {
    // The higher cell comes first, then the lower, then one between, and the same on x and z in
    // the opposite order, so no axis is sorted the way another is.
    var units = List.of(unit(-3, 70, 9), unit(4, 64, -2), unit(0, 66, 5));

    assertEquals(
        Optional.of(new Frame(new Position(-3, 64, -2), new Position(4, 70, 9))),
        Frame.of(units, List.of(), List.of()));
  }

  @Test
  void theFrameOfOneCellIsThatCell() {
    assertEquals(
        Optional.of(new Frame(new Position(5, 70, 5), new Position(5, 70, 5))),
        Frame.of(List.of(unit(5, 70, 5)), List.of(), List.of()));
  }

  @Test
  void confirmCellsWidenTheFrameOfTheWrittenCells() {
    // A confirm cell below and west of the written cell and one above and south of it.
    var confirms = List.of(confirm(-2, 60, 5), confirm(5, 72, 8));

    assertEquals(
        Optional.of(new Frame(new Position(-2, 60, 5), new Position(5, 72, 8))),
        Frame.of(List.of(unit(5, 70, 5)), confirms, List.of()));
  }

  @Test
  void conflictCellsWidenTheFrameOfTheOtherCells() {
    // A conflict cell below and west of the written cell and one above and south of the confirm
    // cell: a plan that blocks still has the frame of every cell it has.
    var conflicts = List.of(new Position(-4, 58, 6), new Position(6, 73, 9));

    assertEquals(
        Optional.of(new Frame(new Position(-4, 58, 5), new Position(6, 73, 9))),
        Frame.of(List.of(unit(5, 70, 5)), List.of(confirm(1, 60, 7)), conflicts));

    assertEquals(
        Optional.of(new Frame(new Position(-4, 58, 6), new Position(6, 73, 9))),
        Frame.of(List.of(), List.of(), conflicts));
  }

  @Test
  void aPlanOfConfirmCellsAloneHasTheFrameOfThem() {
    // A plan that adopts every cell in place writes nothing, and still has cells, so its views do
    // not fail.
    var confirms = List.of(confirm(1, -1, 0), confirm(0, -2, 0));

    assertEquals(
        Optional.of(new Frame(new Position(0, -2, 0), new Position(1, -1, 0))),
        Frame.of(List.of(), confirms, List.of()));
  }
}
