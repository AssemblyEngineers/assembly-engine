package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.GRASS;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.confirm;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.stoneAt;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins base cell planning, ownership, payload checks and adoption behavior.
class CellPlanningAdoptionTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  // The payload of a chest with an empty `Items` list.
  private static final String CHEST_PAYLOAD = "CgAACQAFSXRlbXMAAAAAAAA=";

  private static Map<String, Family> payload(String block) {
    return Map.of(block, CellPlannerFixtures.family(block, CHEST_PAYLOAD, Map.of()));
  }

  @Test
  void anElementSetsEveryCellOfItsBoxToTheDefaultStateOfItsBlockFromWhatTheSnapshotHolds() {
    var grass =
        element("grass", "minecraft:grass_block", new Position(0, 2, 3), new Position(1, 2, 3));

    List<WriteCell> cells = cells(plan(AIR_ONLY, grass));

    // The default state names the property the registry gives, so the grass block is not plain.
    assertEquals(
        List.of(
            write(new Position(0, 2, 3), AIR, GRASS, "grass"),
            write(new Position(1, 2, 3), AIR, GRASS, "grass")),
        cells);
  }

  @Test
  void eachCellIsOwnedUnderCoreBaseByTheElementThatSetsIt() {
    var upper = element("upper", "minecraft:stone", new Position(0, 1, 0), new Position(0, 1, 0));
    var lower = element("lower", "minecraft:dirt", new Position(0, 0, 0), new Position(0, 0, 0));

    List<WriteCell> cells = cells(plan(AIR_ONLY, upper, lower));

    // The bottom-up order puts `lower`'s cell first, so an owner taken
    // from the element order instead of the cell's own element would name `upper` for it.
    assertEquals(
        List.of(
            Optional.of(new PlanCell.Owner("lower", PlanCell.Role.BASE)),
            Optional.of(new PlanCell.Owner("upper", PlanCell.Role.BASE))),
        cells.stream().map(WriteCell::owner).toList());
    assertEquals(new PlanCell.Role("core:base", "body", false), PlanCell.Role.BASE);
  }

  @Test
  void theCellsOfSeveralElementsAreOneListFromTheBottomUp() {
    var upper = element("upper", "minecraft:stone", new Position(0, 1, 0), new Position(1, 1, 1));
    var lower = element("lower", "minecraft:dirt", new Position(5, 0, 5), new Position(5, 0, 5));
    var side = element("side", "minecraft:stone", new Position(3, 1, 0), new Position(3, 1, 0));

    List<WriteCell> cells = cells(plan(AIR_ONLY, upper, lower, side));

    // Ascending y, then z, then x, whichever element a cell belongs to.
    assertEquals(
        List.of(
            new Position(5, 0, 5),
            new Position(0, 1, 0),
            new Position(1, 1, 0),
            new Position(3, 1, 0),
            new Position(0, 1, 1),
            new Position(1, 1, 1)),
        cells.stream().map(WriteCell::at).toList());
    assertEquals(DIRT, cells.getFirst().to());
    assertEquals(STONE, cells.get(1).to());
  }

  @Test
  void aCellTakesItsFromFromTheRunItIsIn() {
    var snapshot =
        PlanData.snapshot(
            0,
            0,
            1,
            1,
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(0, 0),
                    List.of(AIR, DIRT),
                    List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 4095)))));
    var stone = element("stone", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));

    List<WriteCell> cells = cells(plan(snapshot, stone));

    assertEquals(List.of(AIR, DIRT), cells.stream().map(WriteCell::from).toList());
  }

  @Test
  void boxesThatOnlyTouchShareNoCellAndBoxesThatShareACellConflictThere() {
    var left = element("left", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 1));
    var right = element("right", "minecraft:dirt", new Position(2, 0, 0), new Position(3, 0, 1));
    var above = element("above", "minecraft:dirt", new Position(0, 1, 0), new Position(1, 1, 1));
    var shared = element("shared", "minecraft:dirt", new Position(1, 0, 1), new Position(2, 0, 2));

    assertEquals(12, cells(plan(AIR_ONLY, left, right, above)).size());

    CellPlanner.Planned planned = plan(AIR_ONLY, left, shared);

    // Two `cells` elements set a
    // structure
    // part at (1, 0, 1), so each is held and writes none of its other cells either.
    assertEquals(List.of("AE3004 structure left", "AE3004 structure shared"), described(planned));
    assertEquals(List.of(), planned.cells());
    assertEquals(
        List.of(new ConflictCell(new Position(1, 0, 1), List.of("left", "shared"))),
        planned.conflicts());
  }

  @Test
  void boxesMustMeetOnEveryAxisToOverlap() {
    // Each of the three other boxes meets the first on two axes and misses it on the third.
    var low = element("low", "minecraft:stone", new Position(0, 0, 0), new Position(5, 0, 5));
    var aboveIt = element("above", "minecraft:dirt", new Position(0, 1, 0), new Position(5, 1, 5));
    var behindIt =
        element("behind", "minecraft:dirt", new Position(0, 0, 6), new Position(5, 0, 7));
    var besideIt =
        element("beside", "minecraft:dirt", new Position(6, 0, 0), new Position(7, 0, 5));

    assertEquals(36 + 36 + 12 + 12, cells(plan(AIR_ONLY, low, aboveIt, behindIt, besideIt)).size());
  }

  @Test
  void aBlockTheRegistryLacksIsRefusedAtTheElementsName() {
    var glass = element("glass", "minecraft:glass", new Position(0, 0, 0), new Position(0, 0, 0));

    CellPlanner.Planned planned = plan(AIR_ONLY, glass);

    assertEquals(List.of("AE5001 unlisted_block glass"), described(planned));
    assertEquals(glass.place(), planned.findings().getFirst().place());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anElementWithAFindingHasNoCellsAndTheOtherElementsAreStillPlanned() {
    var chest = element("chest", "minecraft:chest", new Position(0, 0, 0), new Position(0, 0, 0));
    var floor = element("floor", "minecraft:stone", new Position(1, 0, 0), new Position(2, 0, 0));

    CellPlanner.Planned planned = plan(AIR_ONLY, chest, floor);

    assertEquals(List.of("AE5001 block_entity chest"), described(planned));
    assertEquals(
        List.of(new Position(1, 0, 0), new Position(2, 0, 0)),
        planned.cells().stream().map(WriteCell::at).toList());
  }

  @Test
  void aBlockWithABlockEntityAndNoDefaultPayloadIsRefused() {
    var chest = element("chest", "minecraft:chest", new Position(0, 0, 0), new Position(0, 0, 0));

    // A default payload for another block does not serve the chest.
    assertEquals(
        List.of("AE5001 block_entity chest"),
        described(plan(payload("minecraft:barrel"), AIR_ONLY, chest)));
  }

  @Test
  void aBlockWithABlockEntityIsSetWithItsFamilysDefaultPayload() {
    var chest = element("chest", "minecraft:chest", new Position(0, 0, 0), new Position(1, 0, 0));
    var payloaded = new Content.WithPayload("minecraft:chest", Map.of(), CHEST_PAYLOAD);

    assertEquals(
        List.of(
            write(new Position(0, 0, 0), AIR, payloaded, "chest"),
            write(new Position(1, 0, 0), AIR, payloaded, "chest")),
        cells(plan(payload("minecraft:chest"), AIR_ONLY, chest)));
  }

  @Test
  void aBlockWithNoBlockEntityWhoseFamilyGivesADefaultPayloadIsRefused() {
    var stone = element("stone", "minecraft:stone", new Position(0, 0, 0), new Position(0, 0, 0));

    CellPlanner.Planned planned = plan(payload("minecraft:stone"), AIR_ONLY, stone);

    assertEquals(List.of("AE5001 no_block_entity stone"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aBlockWithNoBlockEntityWhoseFamilyGivesADefaultPayloadIsRefusedEvenWhenItsCellsAreInPlace() {
    // Every cell is stone already, but an element with a finding of `AE5001` gets no `AE5007`, so
    // it gets that cause alone.
    var snapshot = stoneAt(0, 2);
    var stone = element("stone", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));

    CellPlanner.Planned planned = plan(payload("minecraft:stone"), snapshot, stone);

    assertEquals(List.of("AE5001 no_block_entity stone"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anElementWithOnlySomeCellsInPlaceIsPlannedWithTheCellsThatDifferAndNoFinding() {
    // Only the last of the four cells of `mixed` is stone already.
    var snapshot = stoneAt(3, 1);
    var mixed = element("mixed", "minecraft:stone", new Position(0, 0, 0), new Position(3, 0, 0));
    var untouched =
        element("untouched", "minecraft:dirt", new Position(0, 1, 0), new Position(0, 1, 0));

    List<WriteCell> cells = cells(plan(snapshot, mixed, untouched));

    assertEquals(
        List.of(
            write(new Position(0, 0, 0), AIR, STONE, "mixed"),
            write(new Position(1, 0, 0), AIR, STONE, "mixed"),
            write(new Position(2, 0, 0), AIR, STONE, "mixed"),
            write(new Position(0, 1, 0), AIR, DIRT, "untouched")),
        cells);
  }

  @Test
  void aCellInPlaceBeforeTheOthersOfAnElementIsSkippedAndTheCellsAfterItArePlanned() {
    // The first of the three cells is stone already, so a planner that stopped at the first cell in
    // place would plan none.
    var snapshot = stoneAt(0, 1);
    var row = element("row", "minecraft:stone", new Position(0, 0, 0), new Position(2, 0, 0));

    assertEquals(
        List.of(new Position(1, 0, 0), new Position(2, 0, 0)),
        cells(plan(snapshot, row)).stream().map(WriteCell::at).toList());
  }

  @Test
  void aCellInPlaceBetweenTwoThatDifferIsSkippedAndTheCellsAfterItArePlanned() {
    // The second of the four cells is stone already, so a planner that stopped at the first cell in
    // place after a cell that differs would plan only the first.
    var snapshot = stoneAt(1, 1);
    var row = element("row", "minecraft:stone", new Position(0, 0, 0), new Position(3, 0, 0));

    assertEquals(
        List.of(new Position(0, 0, 0), new Position(2, 0, 0), new Position(3, 0, 0)),
        cells(plan(snapshot, row)).stream().map(WriteCell::at).toList());
  }

  @Test
  void anElementWhoseCellsAllHoldWhatItSetsStillWritesNothingAfterAnElementThatIsPlanned() {
    var snapshot = stoneAt(0, 4);
    // `base` sorts before `same`, so its cells are already planned when `same` is judged.
    var base = element("base", "minecraft:dirt", new Position(0, 1, 0), new Position(0, 1, 0));
    var same = element("same", "minecraft:stone", new Position(0, 0, 0), new Position(3, 0, 0));

    CellPlanner.Planned planned = plan(snapshot, base, same);

    assertEquals(List.of("AE5007 nothing_written same"), described(planned));
    assertEquals(List.of(write(new Position(0, 1, 0), AIR, DIRT, "base")), planned.cells());
  }

  @Test
  void anElementWhoseCellsAllHoldWhatItSetsWritesNothingWhateverTheOthersHold() {
    var snapshot = stoneAt(0, 4);
    var same = element("same", "minecraft:stone", new Position(0, 0, 0), new Position(3, 0, 0));
    var untouched =
        element("untouched", "minecraft:dirt", new Position(0, 1, 0), new Position(0, 1, 0));

    CellPlanner.Planned planned = plan(snapshot, same, untouched);

    assertEquals(List.of("AE5007 nothing_written same"), described(planned));
    assertEquals(List.of(write(new Position(0, 1, 0), AIR, DIRT, "untouched")), planned.cells());
    assertEquals(List.of(), planned.confirms());
  }

  @Test
  void anElementThatAdoptsGetsAConfirmCellForEachCellInPlaceAndWritesTheOthers() {
    // The cells at x 0 and x 2 are stone already. `plain` sets the one at x 0 and the one above
    // it and does not adopt, so the plan has no cell at x 0, and `adopting` sets x 1 to x 3 and
    // adopts x 2.
    var adopting =
        element("adopting", "minecraft:stone", new Position(1, 0, 0), new Position(3, 0, 0), true);
    var plain = element("plain", "minecraft:stone", new Position(0, 0, 0), new Position(0, 1, 0));
    var mixed =
        PlanData.snapshot(
            0,
            0,
            1,
            1,
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(0, 0),
                    List.of(STONE, AIR),
                    List.of(
                        new SnapshotChunk.Run(0, 1),
                        new SnapshotChunk.Run(1, 1),
                        new SnapshotChunk.Run(0, 1),
                        new SnapshotChunk.Run(1, 4093)))));

    CellPlanner.Planned planned = plan(mixed, adopting, plain);

    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, STONE, "adopting"),
            write(new Position(3, 0, 0), AIR, STONE, "adopting"),
            write(new Position(0, 1, 0), AIR, STONE, "plain")),
        planned.cells());
    assertEquals(List.of(confirm(new Position(2, 0, 0), STONE, "adopting")), planned.confirms());
  }

  @Test
  void anElementThatAdoptsEveryCellInPlaceGetsConfirmCellsFromTheBottomUpAndNoFinding() {
    var snapshot = stoneAt(0, 4);
    var upper = element("upper", "minecraft:dirt", new Position(0, 1, 0), new Position(0, 1, 0));
    var same =
        element("same", "minecraft:stone", new Position(2, 0, 0), new Position(3, 0, 0), true);
    var first =
        element("first", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0), true);

    CellPlanner.Planned planned = plan(snapshot, upper, same, first);

    // Neither adopting element is unchanged, and their confirm cells are in one
    // bottom-up list whichever element sorts first by name.
    assertEquals(List.of(), described(planned));
    assertEquals(List.of(write(new Position(0, 1, 0), AIR, DIRT, "upper")), planned.cells());
    assertEquals(
        List.of(
            confirm(new Position(0, 0, 0), STONE, "first"),
            confirm(new Position(1, 0, 0), STONE, "first"),
            confirm(new Position(2, 0, 0), STONE, "same"),
            confirm(new Position(3, 0, 0), STONE, "same")),
        planned.confirms());
  }

  @Test
  void anElementThatAdoptsWithNoCellInPlaceIsPlannedAsIfItDidNot() {
    var plain = element("row", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));
    var adopting =
        element("row", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0), true);

    CellPlanner.Planned planned = plan(AIR_ONLY, adopting);

    assertEquals(List.of(), described(planned));
    assertEquals(cells(plan(AIR_ONLY, plain)), planned.cells());
    assertEquals(List.of(), planned.confirms());
  }

  @Test
  void anElementThatAdoptsAndHasAFindingGetsNoConfirmCell() {
    var snapshot = stoneAt(0, 4);
    var left =
        element("left", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0), true);
    var right =
        element("right", "minecraft:stone", new Position(1, 0, 0), new Position(3, 0, 0), true);

    CellPlanner.Planned planned = plan(snapshot, left, right);

    // Both set the stone already at (1, 0, 0), and two structure
    // parts
    // conflict whatever their content.
    assertEquals(List.of("AE3004 structure left", "AE3004 structure right"), described(planned));
    assertEquals(List.of(), planned.confirms());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aCellHoldingTheBlockInAnotherStateIsPlannedNotTakenAsInPlace() {
    var snowy = new Content.Plain("minecraft:grass_block", Map.of("snowy", "true"));
    var snapshot =
        PlanData.snapshot(
            0,
            0,
            1,
            1,
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(0, 0),
                    List.of(snowy, AIR),
                    List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 4095)))));
    var grass =
        element("grass", "minecraft:grass_block", new Position(0, 0, 0), new Position(0, 0, 0));

    // The block matches but the state does not, so a planner that compared only the block would
    // call the cell in place and refuse the element as unchanged.
    assertEquals(
        List.of(write(new Position(0, 0, 0), snowy, GRASS, "grass")), cells(plan(snapshot, grass)));
  }

  @Test
  void aCellOutsideTheSnapshotOrInAChunkItDidNotReadIsRefusedAsUnknown() {
    var snapshot =
        PlanData.snapshot(0, 0, 2, 1, List.of(PlanData.air(0, 0, 16), PlanData.unsafe(1, 0)));
    var beyond =
        element("beyond", "minecraft:stone", new Position(0, 16, 0), new Position(0, 16, 0));
    var unsafe =
        element("unsafe", "minecraft:stone", new Position(16, 0, 0), new Position(16, 0, 0));
    var fine =
        element("fine", "minecraft:stone", new Position(15, 15, 15), new Position(15, 15, 15));

    // `fine` has a cell, and it floats in the chunk of air.
    assertEquals(
        List.of(
            "AE5001 unknown_content beyond",
            "AE4090 newly_floating fine",
            "AE5001 unknown_content unsafe"),
        described(plan(snapshot, beyond, unsafe, fine)));
  }

  @Test
  void anElementWithSeveralReasonsGetsAFindingForEachInTheOrderOfTheirCauses() {
    var many = element("many", "minecraft:glass", new Position(0, 16, 0), new Position(0, 16, 0));
    var other = element("other", "minecraft:glass", new Position(0, 16, 0), new Position(0, 16, 0));

    // Ordered by place, then code, then cause.
    assertEquals(
        List.of(
            "AE3004 structure many",
            "AE5001 unknown_content many",
            "AE5001 unlisted_block many",
            "AE3004 structure other",
            "AE5001 unknown_content other",
            "AE5001 unlisted_block other"),
        described(plan(AIR_ONLY, many, other)));
  }

  @Test
  void anExtensionElementWritesItsComposedContentWithTheOtherPropertiesAtTheirDefaults() {
    var lever = Map.of("face", "floor", "facing", "east");
    Lowered.Composed gate =
        composed(
            "gate",
            Map.of(
                new Position(1, 0, 0), owned("gate", "minecraft:lever", lever),
                new Position(0, 0, 0), owned("gate", "minecraft:stone", Map.of())));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(gate));

    // `powered` is left to the lever's default state.
    var owner = new PlanCell.Owner("gate", new PlanCell.Role("fixture.shapes:body", "body", false));

    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(
            new WriteCell(new Position(0, 0, 0), AIR, STONE, Optional.of(owner), List.of()),
            new WriteCell(
                new Position(1, 0, 0),
                AIR,
                PlanData.lever("floor", "east"),
                Optional.of(owner),
                List.of())),
        planned.cells());

    // An extension element never adopts.
    assertEquals(List.of(), planned.confirms());
  }

  @Test
  void aCellNoElementOwnsIsWrittenWithAnEmptyOwner() {
    var stone = stoneAt(0, 1);
    Lowered.Composed cut =
        composed(
            "cut",
            Map.of(
                new Position(0, 0, 0),
                new Lowered.SetCell(
                    "minecraft:air",
                    Map.of(),
                    Optional.empty(),
                    Lowered.Standing.AIR,
                    Optional.empty())));

    CellPlanner.Planned planned = plan(stone, List.of(), List.of(cut));

    assertEquals(
        List.of(new WriteCell(new Position(0, 0, 0), STONE, AIR, Optional.empty(), List.of())),
        planned.cells());
  }

  @Test
  void anExtensionElementWhoseCellsAreAllInPlaceWritesNothingAndOneWithNoCellDoesToo() {
    Lowered.Composed same =
        composed("same", Map.of(new Position(0, 0, 0), owned("same", "minecraft:air", Map.of())));
    Lowered.Composed empty = composed("empty", Map.of());

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(empty, same));

    assertEquals(
        List.of("AE5007 sets_no_cells empty", "AE5007 nothing_written same"), described(planned));
    assertEquals(List.of(), planned.cells());
    assertEquals(List.of(), planned.confirms());
  }

  @Test
  void anElementOfADataOnlyKindGetsNoFindingAndItsNeighborsKeepTheirs() {
    Lowered.Composed data = PlanData.dataOnly(CellPlannerFixtures.extension("data"));
    Lowered.Composed same =
        composed("same", Map.of(new Position(0, 0, 0), owned("same", "minecraft:air", Map.of())));
    Lowered.Composed empty = composed("empty", Map.of());

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(data, empty, same));

    assertEquals(
        List.of("AE5007 sets_no_cells empty", "AE5007 nothing_written same"), described(planned));
    assertEquals(List.of(), planned.cells());
  }
}
