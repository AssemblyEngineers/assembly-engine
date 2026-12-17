package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins how a plan is split into stages: each stage takes the consecutive units that fit its cells
/// and its request bytes, a unit that would cross a bound goes whole to the next stage, and a unit
/// that fits no stage refuses the split.
class StagingTest {
  // The request cell of a write from air to stone at [x, 0, 0] with x one digit, written out.
  private static final String CELL =
      "{\"at\":[0,0,0],\"expect\":{\"block\":\"minecraft:air\",\"properties\":{}},"
          + "\"write\":{\"block\":\"minecraft:stone\",\"properties\":{}}}";
  private static final long CELL_BYTES = CELL.getBytes(StandardCharsets.UTF_8).length;

  // Units of the given numbers of cells, at distinct positions of one row.
  private static List<List<WriteCell>> units(int... sizes) {
    var units = new ArrayList<List<WriteCell>>();
    int x = 0;

    for (int size : sizes) {
      var unit = new ArrayList<WriteCell>();

      for (int i = 0; i < size; i++) {
        unit.add(write(new Position(x++ % 10, 0, 0), AIR, STONE, "floor"));
      }

      units.add(unit);
    }

    return units;
  }

  private static List<Integer> staged(Outcome<Staging> outcome) {
    return assertInstanceOf(Staging.class, assertInstanceOf(Outcome.Done.class, outcome).value())
        .stages();
  }

  private static Finding refusal(Outcome<Staging> outcome) {
    return assertInstanceOf(
        Finding.class, assertInstanceOf(Outcome.Refused.class, outcome).findings().getFirst());
  }

  private static Cause refused(Outcome<Staging> outcome) {
    return refusal(outcome).cause();
  }

  // The request bytes of a stage of the units: the array of the arrays of their request cells.
  private static long stageBytes(int... cellsOfUnits) {
    long size = 2 + cellsOfUnits.length - 1L;

    for (int cells : cellsOfUnits) {
      size += 2 + cells - 1L + cells * CELL_BYTES;
    }

    return size;
  }

  @Test
  void eachStageTakesAsManyConsecutiveUnitsAsFitItsCells() {
    // The stages are full but the last.
    var split = Staging.split(2, units(1, 1, 1, 1, 1));

    assertEquals(List.of(2, 2, 1), staged(split));
    assertEquals(
        2,
        assertInstanceOf(Staging.class, assertInstanceOf(Outcome.Done.class, split).value())
            .maxCells());
  }

  @Test
  void aUnitThatWouldCrossTheBoundGoesWholeToTheNextStage() {
    // A split by cell position at 3 would cut the second unit in two. A unit never splits, so the
    // first stage stops at one unit though two cells of the second would still fit.
    assertEquals(List.of(1, 2), staged(Staging.split(3, units(2, 2, 1))));
    assertEquals(List.of(1, 1), staged(Staging.split(3, units(2, 3))));
  }

  @Test
  void aUnitThatFillsAStageExactlyStaysInIt() {
    assertEquals(List.of(1, 1), staged(Staging.split(2, units(2, 2))));
    assertEquals(List.of(2), staged(Staging.split(2, units(1, 1))));
    assertEquals(List.of(2), staged(Staging.split(3, units(1, 2))));
  }

  @Test
  void aStageTakesNoUnitBeforeTheEndOfTheOnesBeforeIt() {
    // The units are not reordered to fill a stage: a small unit after a big one waits its turn.
    assertEquals(List.of(1, 1, 1), staged(Staging.split(3, units(2, 3, 1))));
  }

  @Test
  void aPlanWithNoUnitHasNoStage() {
    assertEquals(List.of(), staged(Staging.split(5, units())));
  }

  @Test
  void stagingCopiesItsStageCounts() {
    var counts = new ArrayList<>(List.of(1, 2));

    var staging = new Staging(3, counts);

    counts.add(3);

    assertEquals(List.of(1, 2), staging.stages());
    assertThrows(UnsupportedOperationException.class, () -> staging.stages().add(4));
  }

  @Test
  void aUnitOfMoreCellsThanTheBoundRefusesTheSplit() {
    // The unit is written in one tick, so no stage holds it.
    assertEquals(Cause.UNIT_CELLS, refused(Staging.split(2, units(1, 3))));
    assertEquals(Cause.UNIT_CELLS, refused(Staging.split(1, units(2))));
  }

  @Test
  void aUnitOfMoreRequestBytesThanFitOnItsOwnRefusesTheSplit() {
    // A stage of one unit is `[` and the unit and `]`.
    long alone = stageBytes(1);

    assertEquals(List.of(1), staged(Staging.split(5, alone, units(1))));
    assertEquals(Cause.UNIT_BYTES, refused(Staging.split(5, alone - 1, units(1))));
    assertEquals(Cause.UNIT_BYTES, refused(Staging.split(5, stageBytes(2) - 1, units(2))));
  }

  @Test
  void aUnitOfTooManyCellsIsRefusedAsCellsBeforeBytes() {
    // The bytes cause is for a plan in which no unit holds more cells than `--stage` gives.
    assertEquals(
        new Finding.Named(Code.PLAN_STAGE, Cause.UNIT_CELLS, Place.NONE, "2"),
        refusal(Staging.split(2, 10, units(3))));
  }

  @Test
  void everyUnitCellCountIsCheckedBeforeAnyUnitBytes() {
    // A byte failure in the first unit cannot outrank a cell failure in a later unit.
    assertEquals(Cause.UNIT_CELLS, refused(Staging.split(2, 2, units(1, 3))));
  }

  @Test
  void aStageClosesBeforeItsRequestBytesPassTheBound() {
    // Two units of one cell fill the bound exactly, the third waits.
    long two = stageBytes(1, 1);

    assertEquals(List.of(2, 1), staged(Staging.split(5, two, units(1, 1, 1))));

    assertEquals(List.of(1, 1, 1), staged(Staging.split(5, two - 1, units(1, 1, 1))));
  }

  @Test
  void theRequestBytesOfAUnitCountItsPayloads() {
    // `from` and `to` are both in the request, with the payload of a block with a block entity.
    String payload = "A".repeat(40);
    var chest = new Content.WithPayload("minecraft:chest", Map.of(), payload);

    String cell =
        "{\"at\":[0,0,0],\"expect\":{\"block\":\"minecraft:chest\",\"payload\":\""
            + payload
            + "\",\"properties\":{}},\"write\":{\"block\":\"minecraft:stone\",\"properties\":{}}}";
    long alone = 4L + cell.getBytes(StandardCharsets.UTF_8).length;

    var units = List.of(List.of(write(new Position(0, 0, 0), chest, STONE, "floor")));

    assertEquals(List.of(1), staged(Staging.split(5, alone, units)));
    assertEquals(Cause.UNIT_BYTES, refused(Staging.split(5, alone - 1, units)));
  }

  @Test
  void aTransactionHoldsAtMost63MiBOfUnits() {
    // 64 MiB of body less the 1 MiB the request's other members are left.
    assertEquals(63L * 1024 * 1024, Staging.MAX_REQUEST_BYTES);
    assertEquals(2_000_000, Staging.MAX_CELLS);
    assertEquals(List.of(3), staged(Staging.split(3, units(1, 1, 1))));
  }

  @Test
  void theSplitWithoutABoundTakesTheMostRequestBytesAStageHas() {
    // A unit whose stage is exactly 66,060,288 bytes fits, and one more
    // byte fits no stage. Only a payload that fills the bound shows which bound the split without
    // one argument uses. A payload is base64 groups of four, so the last bytes are the chest's id.
    long free =
        Staging.MAX_REQUEST_BYTES
            - 4L
            - chestCell("chest", 0).getBytes(StandardCharsets.UTF_8).length;
    int payloadLength = Math.toIntExact(free / 4 * 4);

    String fills = "chest" + "t".repeat(Math.toIntExact(free % 4));

    assertEquals(List.of(1), staged(Staging.split(5, chestUnit(fills, payloadLength))));
    assertEquals(
        Cause.UNIT_BYTES, refused(Staging.split(5, chestUnit(fills + "t", payloadLength))));
  }

  // The request cell of a write at [0, 0, 0] from the named block with a payload of that length.
  private static String chestCell(String name, int payloadLength) {
    return "{\"at\":[0,0,0],\"expect\":{\"block\":\"minecraft:"
        + name
        + "\",\"payload\":\""
        + "A".repeat(payloadLength)
        + "\",\"properties\":{}},\"write\":{\"block\":\"minecraft:stone\",\"properties\":{}}}";
  }

  private static List<List<WriteCell>> chestUnit(String name, int payloadLength) {
    var chest = new Content.WithPayload("minecraft:" + name, Map.of(), "A".repeat(payloadLength));
    return List.of(List.of(write(new Position(0, 0, 0), chest, STONE, "floor")));
  }

  @Test
  void theFileHoldsTheBoundAndTheCountsInCanonicalJson() {
    var staging = new Staging(100, List.of(100, 100, 56));

    assertEquals(
        "{\"max_cells\":100,\"stages\":[100,100,56]}",
        new String(staging.bytes(), StandardCharsets.UTF_8));
  }
}
