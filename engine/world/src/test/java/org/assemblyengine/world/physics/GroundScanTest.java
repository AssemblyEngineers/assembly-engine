package org.assemblyengine.world.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the read down a column for ground: the first cell below the start that is ground, the
/// blocks a read passes, the cells it read in order, and the reason it found none.
class GroundScanTest {
  private static final long MIN_Y = -4;

  private static Position at(long y) {
    return new Position(3, y, -7);
  }

  // A column of the given blocks by y, air at every other y the snapshot holds, and no content
  // below the snapshot's lowest y.
  private static Optional<String> column(Map<Long, String> blocks, Position cell) {
    return cell.y() < MIN_Y
        ? Optional.empty()
        : Optional.of(blocks.getOrDefault(cell.y(), "minecraft:air"));
  }

  @Test
  void findsTheFirstCellBelowTheStartThatIsGroundAndListsEachCellItRead() {
    var blocks = Map.of(1L, "minecraft:stone", -1L, "minecraft:dirt");

    GroundScan scan = GroundScan.below(at(4), List.of(), MIN_Y, cell -> column(blocks, cell));

    assertEquals(
        new GroundScan.Found(at(1), new GroundRead(List.of(), List.of(at(3), at(2), at(1)))), scan);
  }

  @Test
  void passesTheBlocksTheReadNamesAndTakesTheNextOtherBlockForGround() {
    var blocks = Map.of(2L, "minecraft:grass", 1L, "minecraft:snow", 0L, "minecraft:dirt");
    var passes = List.of("minecraft:snow", "minecraft:grass");

    GroundScan scan = GroundScan.below(at(3), passes, MIN_Y, cell -> column(blocks, cell));

    assertEquals(
        new GroundScan.Found(at(0), new GroundRead(passes, List.of(at(2), at(1), at(0)))), scan);
  }

  @Test
  void airIsNeverGroundAndOnlyThePassedBlocksArePassed() {
    assertFalse(GroundScan.ground(List.of(), "minecraft:air"));
    assertTrue(GroundScan.ground(List.of(), "minecraft:cave_air"));
    assertTrue(GroundScan.ground(List.of("minecraft:snow"), "minecraft:stone"));
    assertFalse(GroundScan.ground(List.of("minecraft:snow"), "minecraft:snow"));
  }

  @Test
  void aCellTheReadTakesNoContentForEndsItWithUnknownGroundAndKeepsTheBlocksItPasses() {
    var passes = List.of("minecraft:snow");

    GroundScan scan =
        GroundScan.below(
            at(2),
            passes,
            MIN_Y,
            cell -> cell.y() == 0 ? Optional.empty() : Optional.of("minecraft:snow"));

    assertEquals(
        new GroundScan.Missing(
            GroundScan.Reason.UNKNOWN_GROUND, new GroundRead(passes, List.of(at(1), at(0)))),
        scan);
  }

  @Test
  void aColumnDownToTheLowestYEndsWithNoGroundAndKeepsTheBlocksItPasses() {
    var passes = List.of("minecraft:snow");
    var blocks = Map.of(-3L, "minecraft:snow");

    GroundScan scan = GroundScan.below(at(-2), passes, MIN_Y, cell -> column(blocks, cell));

    // The cell at the lowest y is read; the one below it is listed without a read, since the
    // snapshot holds nothing there.
    assertEquals(
        new GroundScan.Missing(
            GroundScan.Reason.NO_GROUND, new GroundRead(passes, List.of(at(-3), at(-4), at(-5)))),
        scan);
  }

  @Test
  void aStartOnTheLowestYReadsNothingAndHasNoGround() {
    GroundScan scan =
        GroundScan.below(at(MIN_Y), List.of(), MIN_Y, cell -> Optional.of("minecraft:stone"));

    assertEquals(
        new GroundScan.Missing(
            GroundScan.Reason.NO_GROUND, new GroundRead(List.of(), List.of(at(MIN_Y - 1)))),
        scan);
  }

  @Test
  void aStartAtTheLeastLongYListsNoCellBelowIt() {
    GroundScan scan =
        GroundScan.below(
            at(Long.MIN_VALUE), List.of(), Long.MIN_VALUE, cell -> Optional.of("minecraft:stone"));

    assertEquals(
        new GroundScan.Missing(GroundScan.Reason.NO_GROUND, new GroundRead(List.of(), List.of())),
        scan);
  }
}
