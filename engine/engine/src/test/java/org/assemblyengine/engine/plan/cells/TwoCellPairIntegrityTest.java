package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.tallGrass;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.TALL;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.partner;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the integrity of paired cells after planning.
class TwoCellPairIntegrityTest {
  // A snapshot with the lower half of tall grass at the origin and the upper half above it, and
  // air elsewhere.
  private static StoredSnapshot tallGrassAtOrigin() {
    return PlanData.snapshot(
        0,
        0,
        1,
        1,
        List.of(
            new SnapshotChunk.Ok(
                new ChunkPos(0, 0),
                List.of(tallGrass("lower"), AIR, tallGrass("upper")),
                List.of(
                    new SnapshotChunk.Run(0, 1),
                    new SnapshotChunk.Run(1, 255),
                    new SnapshotChunk.Run(2, 1),
                    new SnapshotChunk.Run(1, 3839)))));
  }

  // A snapshot with the lower half of tall grass at the origin and air above it and elsewhere.
  private static StoredSnapshot lowerHalfAtOrigin() {
    return PlanData.snapshot(
        0,
        0,
        1,
        1,
        List.of(
            new SnapshotChunk.Ok(
                new ChunkPos(0, 0),
                List.of(tallGrass("lower"), AIR),
                List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 4095)))));
  }

  // The blocks of `PlanData.supported()` and `TALL`, a second block two cells tall.
  private static Registry supportedWithTall() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    blocks.put(
        TALL,
        new Registry.Family(
            "test",
            new Registry.States(Map.of("half", List.of("upper", "lower")), Map.of("half", "lower")),
            new Registry.Traits(
                false,
                List.of(),
                List.of(
                    partner(Registry.Direction.DOWN, "upper"),
                    partner(Registry.Direction.UP, "lower")),
                List.of(),
                false,
                false)));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  @Test
  void bothHalvesOfATwoCellBlockReplacedByAnotherTwoCellBlockLeaveNoHalfAlone() {
    var plant = element("plant", TALL, new Position(0, 0, 0), new Position(0, 1, 0));

    List<WriteCell> cells = cells(plan(supportedWithTall(), Map.of(), tallGrassAtOrigin(), plant));

    // The new halves are partners of each other, so neither is alone.
    assertEquals(
        List.of(
            write(
                new Position(0, 0, 0),
                tallGrass("lower"),
                new Content.Plain(TALL, Map.of("half", "lower")),
                "plant"),
            write(
                new Position(0, 1, 0),
                tallGrass("upper"),
                new Content.Plain(TALL, Map.of("half", "upper")),
                "plant")),
        cells);
  }

  @Test
  void clearingBothHalvesOfATwoCellBlockLeavesNoHalfAlone() {
    var hole = element("hole", "minecraft:air", new Position(0, 0, 0), new Position(0, 1, 0));

    assertEquals(
        List.of(
            write(new Position(0, 0, 0), tallGrass("lower"), AIR, "hole"),
            write(new Position(0, 1, 0), tallGrass("upper"), AIR, "hole")),
        cells(plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), hole)));
  }

  @Test
  void replacingATwoCellBlockWithAOneCellBlockLeavesNoHalfAlone() {
    var pillar = element("pillar", "minecraft:stone", new Position(0, 0, 0), new Position(0, 1, 0));

    assertEquals(
        List.of(
            write(new Position(0, 0, 0), tallGrass("lower"), STONE, "pillar"),
            write(new Position(0, 1, 0), tallGrass("upper"), STONE, "pillar")),
        cells(plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), pillar)));
  }

  @Test
  void clearingOnlyTheUpperHalfOfATwoCellBlockIsALoneHalf() {
    var hole = element("hole", "minecraft:air", new Position(0, 1, 0), new Position(0, 1, 0));
    var floor = element("floor", "minecraft:stone", new Position(3, 0, 0), new Position(3, 0, 0));

    CellPlanner.Planned planned =
        plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), hole, floor);

    // The lower half would be left beside air, and the other element is planned.
    assertEquals(List.of("AE5001 lone_half hole"), described(planned));
    assertEquals(
        List.of(new Position(3, 0, 0)), planned.cells().stream().map(WriteCell::at).toList());
  }

  @Test
  void clearingOnlyTheLowerHalfOfATwoCellBlockIsALoneHalf() {
    var hole = element("hole", "minecraft:air", new Position(0, 0, 0), new Position(0, 0, 0));

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), hole);

    assertEquals(List.of("AE5001 lone_half hole"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void replacingOnlyTheUpperHalfWithAOneCellBlockIsALoneHalf() {
    var stone = element("stone", "minecraft:stone", new Position(0, 1, 0), new Position(0, 1, 0));

    assertEquals(
        List.of("AE5001 lone_half stone"),
        described(plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), stone)));
  }

  @Test
  void settingTallGrassOverTheUpperHalfOfTallGrassLeavesTheLowerHalfBesideALowerHalf() {
    var shoot =
        element("shoot", "minecraft:tall_grass", new Position(0, 1, 0), new Position(0, 2, 0));

    // The new lower half is the partner of the new upper half, but the old lower half below it is
    // beside a lower half, not an upper one.
    assertEquals(
        List.of("AE5001 lone_half shoot"),
        described(plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), shoot)));
  }

  @Test
  void anUpperHalfSetOverTheAirAboveALowerHalfThatStaysLeavesNoHalfAlone() {
    var upper =
        element(
            "upper", "minecraft:tall_grass", new Position(0, 0, 0), new Position(0, 1, 0), true);

    assertEquals(
        List.of(write(new Position(0, 1, 0), AIR, tallGrass("upper"), "upper")),
        cells(plan(PlanData.supported(), Map.of(), lowerHalfAtOrigin(), upper)));
  }

  @Test
  void aHalfAloneInTheSnapshotIsNotBlamedOnAnElementThatSetsAStoneBesideIt() {
    // The lower half has no upper half above it already, so stone over the air there leaves it as
    // alone as it was.
    var cap = element("cap", "minecraft:stone", new Position(0, 1, 0), new Position(0, 1, 0));

    assertEquals(
        List.of(write(new Position(0, 1, 0), AIR, STONE, "cap")),
        cells(plan(PlanData.supported(), Map.of(), lowerHalfAtOrigin(), cap)));
  }

  @Test
  void twoElementsThatClearTheTwoHalvesBetweenThemLeaveNoHalfAlone() {
    var lower = element("lower", "minecraft:air", new Position(0, 0, 0), new Position(0, 0, 0));
    var upper = element("upper", "minecraft:air", new Position(0, 1, 0), new Position(0, 1, 0));

    assertEquals(
        List.of(
            write(new Position(0, 0, 0), tallGrass("lower"), AIR, "lower"),
            write(new Position(0, 1, 0), tallGrass("upper"), AIR, "upper")),
        cells(plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), lower, upper)));
  }

  @Test
  void anElementWithAnotherFindingWritesNoCellSoTheHalfBesideItIsLeftAlone() {
    // The element that would clear the upper half has an unlisted block, so it writes nothing, and
    // clearing the lower half alone leaves the upper half alone.
    var lower = element("lower", "minecraft:air", new Position(0, 0, 0), new Position(0, 0, 0));
    var upper = element("upper", "minecraft:glass", new Position(0, 1, 0), new Position(0, 1, 0));

    CellPlanner.Planned planned =
        plan(PlanData.supported(), Map.of(), tallGrassAtOrigin(), lower, upper);

    assertEquals(
        List.of("AE5001 lone_half lower", "AE5001 unlisted_block upper"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anExtensionElementThatClearsOnlyTheUpperHalfOfATwoCellBlockIsALoneHalf() {
    Lowered.Composed hole =
        composed("hole", Map.of(new Position(0, 1, 0), owned("hole", "minecraft:air", Map.of())));

    CellPlanner.Planned planned = plan(tallGrassAtOrigin(), List.of(), List.of(hole));

    assertEquals(List.of("AE5001 lone_half hole"), described(planned));
    assertEquals(List.of(), planned.cells());
  }
}
