package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.tallGrass;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.set;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.TALL;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.partner;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins planning of blocks with two partner cells.
class TwoCellBlockPlanningTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();
  private static final String CHEST_PAYLOAD = "CgAACQAFSXRlbXMAAAAAAAA=";

  // The blocks of `PlanData.registry()` and the block `TALL`, with the states and traits given.
  private static Registry withTall(Registry.States states, Registry.Traits traits) {
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    blocks.put(TALL, new Registry.Family("test", states, traits));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  @Test
  void aBlockTwoCellsTallFillsEachColumnWithLowerAndUpperHalvesFromTheBottomUp() {
    // Two columns four cells tall, so each column has two pairs.
    var tuft =
        element(
            "tuft", "minecraft:tall_grass", new Position(0, 0, 0), new Position(1, 3, 0), false);

    List<WriteCell> cells = cells(plan(PlanData.supported(), Map.of(), AIR_ONLY, tuft));

    // The default state, the lower half, has its partner above, so it goes in the
    // lower cell of each pair and the partner state, the upper half, in the cell above it.
    var lower = tallGrass("lower");
    var upper = tallGrass("upper");

    assertEquals(
        List.of(
            write(new Position(0, 0, 0), AIR, lower, "tuft"),
            write(new Position(1, 0, 0), AIR, lower, "tuft"),
            write(new Position(0, 1, 0), AIR, upper, "tuft"),
            write(new Position(1, 1, 0), AIR, upper, "tuft"),
            write(new Position(0, 2, 0), AIR, lower, "tuft"),
            write(new Position(1, 2, 0), AIR, lower, "tuft"),
            write(new Position(0, 3, 0), AIR, upper, "tuft"),
            write(new Position(1, 3, 0), AIR, upper, "tuft")),
        cells);
  }

  @Test
  void aCellsElementThatWinsACellOfABlockTwoCellsTallSetsItToTheHalfOfThatCell() {
    // The upper cell already holds the upper half, which is what `tuft` sets it to, so the
    // extension element that loses the cell finds it in place. Had `tuft` set both cells to the
    // default state, the loser's cell would differ and it would not have written nothing.
    var snapshot =
        PlanData.snapshot(
            0,
            0,
            1,
            1,
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(0, 0),
                    List.of(AIR, tallGrass("upper")),
                    List.of(
                        new SnapshotChunk.Run(0, 256),
                        new SnapshotChunk.Run(1, 1),
                        new SnapshotChunk.Run(0, 3839)))));
    var tuft =
        element("tuft", "minecraft:tall_grass", new Position(0, 0, 0), new Position(0, 1, 0));
    Lowered.Composed hill =
        composed(
            "hill",
            Map.of(
                new Position(0, 1, 0),
                set("hill", "envelope", "minecraft:dirt", Lowered.Standing.ENVELOPE)));

    CellPlanner.Planned planned =
        CellPlannerFixtures.plan(snapshot, List.of(), List.of(hill), tuft);

    assertEquals(List.of("AE5007 nothing_written hill"), described(planned));
    assertEquals(
        List.of(write(new Position(0, 0, 0), AIR, tallGrass("lower"), "tuft")), planned.cells());
  }

  @Test
  void aColumnPairsFromTheLowestCellOfTheBoxWhereverItStarts() {
    // The box starts at an odd y, so a planner that paired cells by the parity of their y instead
    // of by their offset from the box's lowest cell would pair y 1 with y 0 and y 2 with y 3, and
    // write the upper half below the lower one.
    var tuft =
        element("tuft", "minecraft:tall_grass", new Position(0, 1, 0), new Position(0, 2, 0));

    assertEquals(
        List.of(
            write(new Position(0, 1, 0), AIR, tallGrass("lower"), "tuft"),
            write(new Position(0, 2, 0), AIR, tallGrass("upper"), "tuft")),
        cells(plan(PlanData.supported(), Map.of(), AIR_ONLY, tuft)));
  }

  @Test
  void aDefaultStateWhosePartnerIsBelowGoesInTheUpperCellOfEachPair() {
    // The default state is the upper half, so a planner that put the default state in the lower
    // cell of each pair would write two upper halves over two lower ones.
    var states =
        new Registry.States(Map.of("half", List.of("upper", "lower")), Map.of("half", "upper"));
    var traits =
        new Registry.Traits(
            false,
            List.of(),
            List.of(
                partner(Registry.Direction.DOWN, "upper"), partner(Registry.Direction.UP, "lower")),
            List.of(),
            false,
            false);
    var tuft = element("tuft", TALL, new Position(0, 4, 0), new Position(0, 5, 0));

    List<WriteCell> cells = cells(plan(withTall(states, traits), Map.of(), AIR_ONLY, tuft));

    assertEquals(
        List.of(
            write(
                new Position(0, 4, 0),
                AIR,
                new Content.Plain(TALL, Map.of("half", "lower")),
                "tuft"),
            write(
                new Position(0, 5, 0),
                AIR,
                new Content.Plain(TALL, Map.of("half", "upper")),
                "tuft")),
        cells);
  }

  @Test
  void thePartnerStateKeepsEveryOtherPropertyOfTheDefaultState() {
    // A door's halves differ in `half` alone. The state that also turns `facing` differs in two
    // properties, and turning `facing` alone keeps a partner above, so neither is the partner
    // state.
    var states =
        new Registry.States(
            Map.of("facing", List.of("north", "south"), "half", List.of("upper", "lower")),
            Map.of("facing", "south", "half", "lower"));
    var traits =
        new Registry.Traits(
            false,
            List.of(),
            List.of(
                partner(Registry.Direction.DOWN, "upper"), partner(Registry.Direction.UP, "lower")),
            List.of(),
            false,
            false);
    var door = element("door", TALL, new Position(0, 0, 0), new Position(0, 1, 0));

    List<WriteCell> cells = cells(plan(withTall(states, traits), Map.of(), AIR_ONLY, door));

    assertEquals(
        List.of(
            new Content.Plain(TALL, Map.of("facing", "south", "half", "lower")),
            new Content.Plain(TALL, Map.of("facing", "south", "half", "upper"))),
        cells.stream().map(WriteCell::to).toList());
  }

  @Test
  void aBlockTwoCellsTallInABoxAnOddNumberOfCellsTallIsALoneHalf() {
    var one = element("one", "minecraft:tall_grass", new Position(0, 0, 0), new Position(0, 0, 0));
    var three =
        element("three", "minecraft:tall_grass", new Position(2, 0, 0), new Position(3, 2, 0));
    var two = element("two", "minecraft:tall_grass", new Position(5, 0, 0), new Position(5, 1, 0));

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), AIR_ONLY, one, three, two);

    // Heights 1 and 3 each leave a half alone, and the element of height 2 beside
    // them is still planned.
    assertEquals(List.of("AE5001 lone_half one", "AE5001 lone_half three"), described(planned));
    assertEquals(
        List.of(new Position(5, 0, 0), new Position(5, 1, 0)),
        planned.cells().stream().map(WriteCell::at).toList());
  }

  @Test
  void anElementThatAdoptsALoneHalfGetsTheFindingAndNoConfirmCell() {
    // The cell holds the lower half already, which an adopting element would confirm if the
    // finding did not come first.
    var snapshot =
        PlanData.snapshot(
            0,
            0,
            1,
            1,
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(0, 0),
                    List.of(tallGrass("lower"), AIR),
                    List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 4095)))));
    var tuft =
        element("tuft", "minecraft:tall_grass", new Position(0, 0, 0), new Position(0, 0, 0), true);

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), snapshot, tuft);

    assertEquals(List.of("AE5001 lone_half tuft"), described(planned));
    assertEquals(List.of(), planned.cells());
    assertEquals(List.of(), planned.confirms());
  }

  @Test
  void aBlockTwoCellsTallWithNoPartnerStateIsALoneHalfWhateverItsBoxsHeight() {
    var upperHasNoPartner =
        withTall(
            new Registry.States(Map.of("half", List.of("upper", "lower")), Map.of("half", "lower")),
            new Registry.Traits(
                false,
                List.of(),
                List.of(partner(Registry.Direction.UP, "lower")),
                List.of(),
                false,
                false));
    var twoWithAPartnerBelow =
        withTall(
            new Registry.States(
                Map.of("half", List.of("upper", "top", "lower")), Map.of("half", "lower")),
            new Registry.Traits(
                false,
                List.of(),
                List.of(
                    partner(Registry.Direction.DOWN, "upper"),
                    partner(Registry.Direction.DOWN, "top"),
                    partner(Registry.Direction.UP, "lower")),
                List.of(),
                false,
                false));
    var tuft = element("tuft", TALL, new Position(0, 0, 0), new Position(0, 1, 0));

    // No state has its partner below, and then two do, so neither block has a partner state.
    assertEquals(
        List.of("AE5001 lone_half tuft"),
        described(plan(upperHasNoPartner, Map.of(), AIR_ONLY, tuft)));
    assertEquals(
        List.of("AE5001 lone_half tuft"),
        described(plan(twoWithAPartnerBelow, Map.of(), AIR_ONLY, tuft)));
  }

  @Test
  void aBlockWhoseDefaultStateHasNoPartnerIsNotTwoCellsTall() {
    // Only the upper half has a partner, so the block sets its default state in each cell of a box
    // one cell tall and has no lone half.
    var registry =
        withTall(
            new Registry.States(Map.of("half", List.of("upper", "lower")), Map.of("half", "lower")),
            new Registry.Traits(
                false,
                List.of(),
                List.of(partner(Registry.Direction.DOWN, "upper")),
                List.of(),
                false,
                false));
    var tuft = element("tuft", TALL, new Position(0, 0, 0), new Position(0, 0, 0));

    assertEquals(
        List.of(
            write(
                new Position(0, 0, 0),
                AIR,
                new Content.Plain(TALL, Map.of("half", "lower")),
                "tuft")),
        cells(plan(registry, Map.of(), AIR_ONLY, tuft)));
  }

  @Test
  void eachHalfOfABlockTwoCellsTallWithABlockEntityHasTheDefaultPayload() {
    var registry =
        withTall(
            new Registry.States(Map.of("half", List.of("upper", "lower")), Map.of("half", "lower")),
            new Registry.Traits(
                true,
                List.of(),
                List.of(
                    partner(Registry.Direction.DOWN, "upper"),
                    partner(Registry.Direction.UP, "lower")),
                List.of(),
                false,
                false));
    var tuft = element("tuft", TALL, new Position(0, 0, 0), new Position(0, 1, 0));

    assertEquals(
        List.of(
            write(
                new Position(0, 0, 0),
                AIR,
                new Content.WithPayload(TALL, Map.of("half", "lower"), CHEST_PAYLOAD),
                "tuft"),
            write(
                new Position(0, 1, 0),
                AIR,
                new Content.WithPayload(TALL, Map.of("half", "upper"), CHEST_PAYLOAD),
                "tuft")),
        cells(plan(registry, Map.of(TALL, CHEST_PAYLOAD), AIR_ONLY, tuft)));
  }

  @Test
  void aStackOfLowerHalvesIsReplannedAsLowerAndUpperHalves() {
    // Both cells hold the lower half, so the lower cell is in place and only the upper is written.
    var snapshot =
        PlanData.snapshot(
            0,
            0,
            1,
            1,
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(0, 0),
                    List.of(tallGrass("lower"), AIR),
                    List.of(
                        new SnapshotChunk.Run(0, 1),
                        new SnapshotChunk.Run(1, 255),
                        new SnapshotChunk.Run(0, 1),
                        new SnapshotChunk.Run(1, 3839)))));
    var tuft =
        element("tuft", "minecraft:tall_grass", new Position(0, 0, 0), new Position(0, 1, 0));

    assertEquals(
        List.of(write(new Position(0, 1, 0), tallGrass("lower"), tallGrass("upper"), "tuft")),
        cells(plan(PlanData.supported(), Map.of(), snapshot, tuft)));
  }

  // A registry whose block `TALL` turns on `facing` and `half`, facing south and lower by default.
  private static Registry facingTall() {
    var states =
        new Registry.States(
            Map.of("facing", List.of("north", "south"), "half", List.of("upper", "lower")),
            Map.of("facing", "south", "half", "lower"));
    var traits =
        new Registry.Traits(
            false,
            List.of(),
            List.of(
                partner(Registry.Direction.DOWN, "upper"), partner(Registry.Direction.UP, "lower")),
            List.of(),
            false,
            false);

    return withTall(states, traits);
  }

  // A cells element of `TALL` with the properties given.
  private static Site.Element door(int top, Map<String, String> properties) {
    var sorted = new TreeMap<>(properties);
    return new Site.Element(
        "door",
        new Place.Position("door.ae", 1, 7),
        new Box(new Position(0, 0, 0), new Position(0, top, 0)),
        TALL,
        false,
        sorted);
  }

  @Test
  void anElementsPropertiesGoOverTheDefaultStateInBothHalves() {
    List<WriteCell> cells =
        cells(plan(facingTall(), Map.of(), AIR_ONLY, door(1, Map.of("facing", "north"))));

    assertEquals(
        List.of(
            new Content.Plain(TALL, Map.of("facing", "north", "half", "lower")),
            new Content.Plain(TALL, Map.of("facing", "north", "half", "upper"))),
        cells.stream().map(WriteCell::to).toList());
  }

  @Test
  void aGivenHalfSetsTheSameTwoCellsWhicheverHalfItNames() {
    var plain = cells(plan(facingTall(), Map.of(), AIR_ONLY, door(1, Map.of("facing", "north"))));
    var lower =
        cells(
            plan(
                facingTall(),
                Map.of(),
                AIR_ONLY,
                door(1, Map.of("facing", "north", "half", "lower"))));
    var upper =
        cells(
            plan(
                facingTall(),
                Map.of(),
                AIR_ONLY,
                door(1, Map.of("facing", "north", "half", "upper"))));

    assertEquals(plain, lower);
    assertEquals(plain, upper);
  }

  @Test
  void aPropertyTheBlockLacksOrAValueItDoesNotTakeIsAnInvalidStateAndNoLoneHalf() {
    // The box is three cells tall, which would be a lone half if the state were real.
    for (Map<String, String> properties :
        List.of(Map.of("colour", "red"), Map.of("facing", "up"))) {
      CellPlanner.Planned planned = plan(facingTall(), Map.of(), AIR_ONLY, door(2, properties));

      assertEquals(List.of("AE5001 invalid_state door"), described(planned));
      assertEquals(List.of(), planned.cells());
    }
  }

  @Test
  void aBoxAnOddNumberOfCellsTallIsStillALoneHalfWithProperties() {
    CellPlanner.Planned planned =
        plan(facingTall(), Map.of(), AIR_ONLY, door(2, Map.of("facing", "north")));

    assertEquals(List.of("AE5001 lone_half door"), described(planned));
  }

  @Test
  void aStateTheSyncProtocolRefusesIsAFindingEvenWhereAnotherElementSharesItsCell() {
    // A value of 65 characters cannot be content, so composing the shared cell must not build it.
    var shared = element("shared", "minecraft:stone", new Position(0, 0, 0), new Position(0, 1, 0));
    var long65 = "x".repeat(65);

    CellPlanner.Planned planned =
        plan(facingTall(), Map.of(), AIR_ONLY, door(1, Map.of("facing", long65)), shared);

    assertEquals(
        List.of("AE3004 structure door", "AE5001 invalid_state door", "AE3004 structure shared"),
        described(planned));
  }
}
