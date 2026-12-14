package org.assemblyengine.engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// Pins how design cells are cut to a region: a run keeps the part inside, whole rows outside go,
/// and the cut runs stay in order and stay maximal.
class DesignCellsTest {
  private static DesignCells.Owned stone(long x, long y, long z, long length) {
    return new DesignCells.Owned(
        x,
        y,
        z,
        length,
        DesignCells.Role.WRITE,
        "minecraft:stone",
        Map.of(),
        "floor",
        false,
        false);
  }

  @Test
  void aRunIsCutToTheXRangeOfTheRegionOnBothEnds() {
    var cells = new DesignCells(List.of(stone(2, 0, 0, 10)));

    var cut = cells.within(new DesignCells.Region(4, 0, 0, 7, 0, 0));

    assertEquals(List.of(stone(4, 0, 0, 4)), cut.runs());
  }

  @Test
  void aRunInsideTheRegionIsKeptWhole() {
    var cells = new DesignCells(List.of(stone(2, 0, 0, 3)));

    assertEquals(cells, cells.within(new DesignCells.Region(2, 0, 0, 4, 0, 0)));
  }

  @Test
  void aRunTouchingTheRegionAtOneCellKeepsThatCell() {
    var cells = new DesignCells(List.of(stone(0, 0, 0, 3), stone(10, 0, 0, 3)));

    var cut = cells.within(new DesignCells.Region(2, 0, 0, 10, 0, 0));

    assertEquals(List.of(stone(2, 0, 0, 1), stone(10, 0, 0, 1)), cut.runs());
  }

  @Test
  void aRunOutsideTheRegionOnYOrZIsLeftOutOnEachSide() {
    var cells =
        new DesignCells(
            List.of(
                stone(0, 0, 0, 2),
                stone(0, 1, 0, 2),
                stone(0, 1, 1, 2),
                stone(0, 1, 2, 2),
                stone(0, 2, 2, 2)));

    var cut = cells.within(new DesignCells.Region(0, 1, 1, 1, 1, 1));

    assertEquals(List.of(stone(0, 1, 1, 2)), cut.runs());
  }

  @Test
  void aConflictIsCutLikeAnyRun() {
    var conflict = new DesignCells.Conflict(0, 0, 0, 5, List.of("a", "b"));

    var cut = new DesignCells(List.of(conflict)).within(new DesignCells.Region(1, 0, 0, 2, 0, 0));

    assertEquals(List.of(new DesignCells.Conflict(1, 0, 0, 2, List.of("a", "b"))), cut.runs());
  }

  @Test
  void aRunIsContinuedOnlyByTheNextCellOfTheSameRowThatAgreesInEverythingButItsPlace() {
    var run = stone(0, 0, 0, 2);

    assertEquals(true, run.continuedBy(stone(2, 0, 0, 1)));
    assertEquals(false, run.continuedBy(stone(3, 0, 0, 1)));
    assertEquals(false, run.continuedBy(stone(2, 1, 0, 1)));
    assertEquals(false, run.continuedBy(stone(2, 0, 1, 1)));
    // The same block as a clear, which the block alone does not tell apart.
    assertEquals(
        false,
        run.continuedBy(
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.CLEAR,
                "minecraft:stone",
                Map.of(),
                "floor",
                false,
                false)));
    assertEquals(
        false,
        run.continuedBy(
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:dirt",
                Map.of(),
                "floor",
                false,
                false)));
    assertEquals(
        false,
        run.continuedBy(
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "road",
                false,
                false)));
    assertEquals(
        false,
        run.continuedBy(
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "floor",
                true,
                false)));
    assertEquals(
        false,
        run.continuedBy(
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "floor",
                false,
                true)));
    assertEquals(
        false,
        run.continuedBy(
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of("facing", "north"),
                "floor",
                false,
                false)));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(2, 0, 0, 1, List.of("a", "b"))));
  }

  @Test
  void aConflictIsContinuedOnlyByTheSameContenders() {
    var run = new DesignCells.Conflict(0, 0, 0, 1, List.of("a", "b"));

    assertEquals(true, run.continuedBy(new DesignCells.Conflict(1, 0, 0, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(1, 0, 0, 1, List.of("a", "c"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(2, 0, 0, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(1, 1, 0, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(1, 0, 1, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(stone(1, 0, 0, 1)));
  }

  @Test
  void aRegionWhoseMinimumIsPastItsMaximumOnAnAxisIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> new DesignCells.Region(1, 0, 0, 0, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> new DesignCells.Region(0, 1, 0, 0, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> new DesignCells.Region(0, 0, 1, 0, 0, 0));
  }
}
