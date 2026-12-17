package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.GRASS;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.BARS;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.FENCE;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.UNOWNED_AIR;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.confirm;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.fenced;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.side;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.slab;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.unmasked;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Predicts connection properties from neighboring planned and held block content.
class CellConnectionPredictionTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();
  private static final String CHEST_PAYLOAD = "CgAACQAFSXRlbXMAAAAAAAA=";

  // A rule that sets its property to `true` when the neighbor in the direction matches an entry,
  // and to `false` when it matches none.
  private static Connection rule(Registry.Direction direction, Connection.Neighbor... neighbors) {
    return new Connection(direction, "true", "false", List.of(neighbors));
  }

  // The fence's family with the rules and a mask that names nothing, so that the cases here show
  // what the rules predict and not which differences the game owns.
  private static Map<String, Family> fences(Map<String, Connection> rules) {
    return Map.of(FENCE, unmasked(FENCE, rules));
  }

  // The fence's family with the rules, whose mask names each property a rule predicts.
  private static Map<String, Family> maskedFences() {
    return Map.of(
        FENCE,
        family(
            FENCE,
            Map.of(
                "east", rule(Registry.Direction.EAST, any("minecraft:stone"), any(FENCE)),
                "west", rule(Registry.Direction.WEST, any("minecraft:stone"), any(FENCE)))));
  }

  // The fence's family that connects east and west to stone and to another fence.
  private static Map<String, Family> fences() {
    return fences(
        Map.of(
            "east", rule(Registry.Direction.EAST, any("minecraft:stone"), any(FENCE)),
            "west", rule(Registry.Direction.WEST, any("minecraft:stone"), any(FENCE))));
  }

  private static Content fence(boolean east, boolean west) {
    return new Content.Plain(
        FENCE, Map.of("east", String.valueOf(east), "west", String.valueOf(west)));
  }

  @Test
  void aFenceConnectsToANeighborTheDesignSetsAndToOneTheSnapshotHoldsAndNotToOneMatchingNoEntry() {
    var snapshot = holding(Map.of(new Position(0, 0, 0), STONE));
    var line = element("line", FENCE, new Position(1, 0, 0), new Position(2, 0, 0));

    // The first fence's west is the stone the snapshot
    // holds and its east the fence the design sets, and the second fence's east is air.
    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, fence(true, true), "line"),
            write(new Position(2, 0, 0), AIR, fence(false, true), "line")),
        cells(predicted(fences(), snapshot, List.of(), line)));
  }

  @Test
  void aNeighborTheSnapshotGivesNoContentLeavesThePropertyAsTheDesignSetsIt() {
    var snapshot = holding(Map.of(new Position(14, 0, 0), STONE));
    // The cell east of x 15 is in a chunk the snapshot does not hold.
    var edge = element("edge", FENCE, new Position(15, 0, 0), new Position(15, 0, 0));

    // `east` stays true, as the default state sets it.
    assertEquals(
        List.of(write(new Position(15, 0, 0), AIR, fence(true, true), "edge")),
        cells(predicted(fences(), snapshot, List.of(), edge)));
  }

  @Test
  void aRuleWhosePropertyOrValuesTheRegistryDoesNotGiveTheBlockPredictsNothing() {
    // Stone is on every side the rules look at, so any of them that applied would predict.
    var snapshot =
        holding(
            Map.of(
                new Position(0, 0, 1), STONE,
                new Position(2, 0, 1), STONE,
                new Position(1, 0, 0), STONE));
    var post = element("post", FENCE, new Position(1, 0, 1), new Position(1, 0, 1));
    var stone = List.of(any("minecraft:stone"));
    Map<String, Family> families =
        fences(
            Map.of(
                // The registry gives the fence no `north`.
                "north", rule(Registry.Direction.NORTH, any("minecraft:stone")),
                // Neither value is one of `east`'s.
                "east", new Connection(Registry.Direction.EAST, "low", "no", stone),
                // `tall` is not one of `west`'s values, though `true` is.
                "west", new Connection(Registry.Direction.WEST, "true", "tall", stone)));

    // The cell is the default state.
    assertEquals(
        List.of(write(new Position(1, 0, 1), AIR, fence(true, false), "post")),
        cells(predicted(families, snapshot, List.of(), post)));
  }

  @Test
  void aRuleWhoseConnectedValueAloneIsNotTheBlocksPredictsNothing() {
    // Stone is west of the post, and nothing east of it.
    var snapshot = holding(Map.of(new Position(0, 0, 0), STONE));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var stone = List.of(any("minecraft:stone"));
    Map<String, Family> families =
        fences(
            Map.of(
                // `low` is not one of `west`'s values, though `false` is: connecting to the
                // stone would write it.
                "west", new Connection(Registry.Direction.WEST, "low", "false", stone),
                // The same for `east`, whose unconnected value `false` would be written for the
                // air east of the post, though it differs from the default state's `true`.
                "east", new Connection(Registry.Direction.EAST, "low", "false", stone)));

    // The cell is the default state.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(true, false), "post")),
        cells(predicted(families, snapshot, List.of(), post)));
  }

  @Test
  void eachDirectionLooksAtTheNeighborOnItsOwnSide() {
    var at = new Position(5, 5, 5);
    var neighbors =
        Map.of(
            Registry.Direction.NORTH, new Position(5, 5, 4),
            Registry.Direction.SOUTH, new Position(5, 5, 6),
            Registry.Direction.EAST, new Position(6, 5, 5),
            Registry.Direction.WEST, new Position(4, 5, 5),
            Registry.Direction.UP, new Position(5, 6, 5),
            Registry.Direction.DOWN, new Position(5, 4, 5));
    var rules = new TreeMap<String, Connection>();

    for (Registry.Direction direction : Registry.Direction.values()) {
      rules.put(side(direction), rule(direction, any("minecraft:stone")));
    }

    Map<String, Family> families = Map.of(BARS, family(BARS, rules));
    var post = element("post", BARS, at, at);

    // With stone on one side only, only the property of that side is true.
    for (Registry.Direction direction : Registry.Direction.values()) {
      var properties = new TreeMap<String, String>();

      for (Registry.Direction other : Registry.Direction.values()) {
        properties.put(side(other), String.valueOf(other == direction));
      }

      assertEquals(
          List.of(write(at, AIR, new Content.Plain(BARS, properties), "post")),
          cells(
              predicted(
                  families, holding(Map.of(neighbors.get(direction), STONE)), List.of(), post)),
          direction.toString());
    }
  }

  @Test
  void aNeighborEntryWithWhenMatchesOnlyAContentThatHoldsEachOfItsProperties() {
    var snowy = new Content.Plain("minecraft:grass_block", Map.of("snowy", "true"));
    var snapshot = holding(Map.of(new Position(0, 0, 0), snowy, new Position(2, 0, 0), GRASS));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var onSnow = new Connection.Neighbor.Block("minecraft:grass_block", Map.of("snowy", "true"));
    Map<String, Family> families =
        fences(
            Map.of(
                "east", rule(Registry.Direction.EAST, onSnow),
                "west", rule(Registry.Direction.WEST, onSnow)));

    // The grass to the east is the block of the entry but not snowy.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(false, true), "post")),
        cells(predicted(families, snapshot, List.of(), post)));
  }

  // The fence's family whose east and west rules end with a sturdy entry for the face toward the
  // fence, as the vanilla pack's do.
  private static Map<String, Family> sturdyFences(
      Registry.Direction eastFace, Registry.Direction westFace) {
    return fences(
        Map.of(
            "east",
            rule(Registry.Direction.EAST, any(FENCE), new Connection.Neighbor.Sturdy(eastFace)),
            "west",
            rule(Registry.Direction.WEST, any(FENCE), new Connection.Neighbor.Sturdy(westFace))));
  }

  @Test
  void aSturdyEntryMatchesANeighborTheSnapshotAndTheDesignGiveTheFaceToward() {
    var snapshot = holding(Map.of(new Position(0, 0, 0), slab("double")));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var stone = element("stone", "minecraft:stone", new Position(2, 0, 0), new Position(2, 0, 0));

    // The design's stone to the east and the snapshot's double slab to
    // the west each list the face toward the fence, whichever is written first.
    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, fence(true, true), "post"),
            write(new Position(2, 0, 0), AIR, STONE, "stone")),
        cells(
            predicted(
                sturdy(),
                sturdyFences(Registry.Direction.WEST, Registry.Direction.EAST),
                snapshot,
                List.of(),
                post,
                stone)));
  }

  @Test
  void aSturdyEntryDoesNotMatchANeighborWhoseStateLacksTheFace() {
    // The bottom slab to the east is sturdy only down, and the top slab to the west only up.
    var snapshot =
        holding(Map.of(new Position(2, 0, 0), slab("bottom"), new Position(0, 0, 0), slab("top")));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));

    // Neither lists the face toward the fence.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(false, false), "post")),
        cells(
            predicted(
                sturdy(),
                sturdyFences(Registry.Direction.WEST, Registry.Direction.EAST),
                snapshot,
                List.of(),
                post)));
  }

  @Test
  void aSturdyEntryLooksForTheFaceItNames() {
    var snapshot =
        holding(Map.of(new Position(2, 0, 0), slab("top"), new Position(0, 0, 0), slab("bottom")));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));

    // The face the entry names, up for the east rule and down for the west rule, is
    // the one the slabs list, though neither is the face toward the fence.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(true, true), "post")),
        cells(
            predicted(
                sturdy(),
                sturdyFences(Registry.Direction.UP, Registry.Direction.DOWN),
                snapshot,
                List.of(),
                post)));
  }

  @Test
  void aSturdyEntryDoesNotMatchABlockTheDumpDoesNotList() {
    var unlisted = new Content.Plain("minecraft:unlisted", Map.of());
    var snapshot =
        holding(Map.of(new Position(2, 0, 0), unlisted, new Position(0, 0, 0), unlisted));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));

    // The dump lists no such block, so it has no sturdy face.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(false, false), "post")),
        cells(
            predicted(
                sturdy(),
                sturdyFences(Registry.Direction.WEST, Registry.Direction.EAST),
                snapshot,
                List.of(),
                post)));
  }

  @Test
  void aSturdyEntryMatchesNothingAgainstADumpWithNoSturdyTrait() {
    var snapshot = holding(Map.of(new Position(2, 0, 0), STONE, new Position(0, 0, 0), STONE));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));

    // The fenced registry lists stone and gives it no sturdy face.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(false, false), "post")),
        cells(
            predicted(
                fenced(),
                sturdyFences(Registry.Direction.WEST, Registry.Direction.EAST),
                snapshot,
                List.of(),
                post)));
  }

  private static final Content PUMPKIN = new Content.Plain("minecraft:pumpkin", Map.of());

  // The sturdy registry with a pumpkin whose six faces are sturdy, which the dump marks as an
  // exception for connection when `exception` is true.
  private static Registry withPumpkin(boolean exception) {
    var blocks = new LinkedHashMap<>(sturdy().blocks());
    blocks.put(
        "minecraft:pumpkin",
        RegistryFixtures.family(
            new Registry.States(Map.of(), Map.of()),
            new Registry.Traits(
                false,
                List.of(),
                List.of(),
                List.of(new Registry.FaceRule(List.of(Registry.Direction.values()), Map.of())),
                false,
                exception)));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  @Test
  void aSturdyEntryDoesNotMatchABlockTheDumpMarksAnExceptionForConnection() {
    // The snapshot's pumpkin to the west and the design's to the east list the face toward the
    // fence, as every state of the block does.
    var snapshot = holding(Map.of(new Position(0, 0, 0), PUMPKIN));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var pumpkin =
        element("pumpkin", "minecraft:pumpkin", new Position(2, 0, 0), new Position(2, 0, 0));

    // The dump marks the block an exception, so neither
    // side connects.
    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, fence(false, false), "post"),
            write(new Position(2, 0, 0), AIR, PUMPKIN, "pumpkin")),
        cells(
            predicted(
                withPumpkin(true),
                sturdyFences(Registry.Direction.WEST, Registry.Direction.EAST),
                snapshot,
                List.of(),
                post,
                pumpkin)));
  }

  @Test
  void aSturdyEntryMatchesABlockTheDumpDoesNotMarkAnExceptionForConnection() {
    var snapshot = holding(Map.of(new Position(0, 0, 0), PUMPKIN));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var pumpkin =
        element("pumpkin", "minecraft:pumpkin", new Position(2, 0, 0), new Position(2, 0, 0));

    // A dump that lists the pumpkin without the trait, as one fetched
    // before the trait does, marks no block, so both sides connect.
    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, fence(true, true), "post"),
            write(new Position(2, 0, 0), AIR, PUMPKIN, "pumpkin")),
        cells(
            predicted(
                withPumpkin(false),
                sturdyFences(Registry.Direction.WEST, Registry.Direction.EAST),
                snapshot,
                List.of(),
                post,
                pumpkin)));
  }

  @Test
  void aBlockEntryStillMatchesABlockTheDumpMarksAnExceptionForConnection() {
    var snapshot = holding(Map.of(new Position(0, 0, 0), PUMPKIN, new Position(2, 0, 0), PUMPKIN));
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var named = new Connection.Neighbor.Block("minecraft:pumpkin", Map.of());
    Map<String, Family> families =
        fences(
            Map.of(
                "east", rule(Registry.Direction.EAST, named),
                "west", rule(Registry.Direction.WEST, named)));

    // Only a sturdy entry leaves out the exceptions.
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(true, true), "post")),
        cells(predicted(withPumpkin(true), families, snapshot, List.of(), post)));
  }

  @Test
  void aCellIsInPlaceWhenTheSnapshotHoldsItsPlannedContentAndNotItsDefaultState() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var adopting = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0), true);
    var planned = fence(false, true);
    var holdsPlanned =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(1, 0, 0), planned));
    var holdsDefault =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(1, 0, 0), fence(true, false)));

    // A cell holding its planned content is in place, so
    // an element that does not adopt it writes nothing and one that does confirms it.
    CellPlanner.Planned unchanged = predicted(fences(), holdsPlanned, List.of(), post);

    assertEquals(List.of("AE5007 nothing_written post"), described(unchanged));
    assertEquals(List.of(), unchanged.cells());

    CellPlanner.Planned adopted = predicted(fences(), holdsPlanned, List.of(), adopting);

    assertEquals(List.of(confirm(new Position(1, 0, 0), planned, "post")), adopted.confirms());
    assertEquals(List.of(), cells(adopted));

    // A cell holding the default state the design sets is not in place when a rule predicts
    // otherwise.
    assertEquals(
        List.of(write(new Position(1, 0, 0), fence(true, false), planned, "post")),
        cells(predicted(fences(), holdsDefault, List.of(), post)));
  }

  @Test
  void aCellThatDiffersFromItsPlannedContentOnlyInAPropertyTheMaskNamesIsInPlace() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    // The rules predict `east` false and `west` true here, and the snapshot holds the default
    // state, which the family's mask says the game may change.
    var holdsDefault =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(1, 0, 0), fence(true, false)));

    CellPlanner.Planned planned = predicted(maskedFences(), holdsDefault, List.of(), post);

    assertEquals(List.of("AE5007 nothing_written post"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void theSeenContentOfASetCellIsWhatTheDesignSetsItToBeforeItsOwnPrediction() {
    // `east` connects only to a fence whose `west` is false, which the second fence's default state
    // is and its planned content is not.
    Map<String, Family> families =
        fences(
            Map.of(
                "east",
                    rule(
                        Registry.Direction.EAST,
                        new Connection.Neighbor.Block(FENCE, Map.of("west", "false"))),
                "west", rule(Registry.Direction.WEST, any(FENCE))));
    var line = element("line", FENCE, new Position(1, 0, 0), new Position(2, 0, 0));

    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, fence(true, false), "line"),
            write(new Position(2, 0, 0), AIR, fence(false, true), "line")),
        cells(predicted(families, AIR_ONLY, List.of(), line)));
  }

  @Test
  void aCellOfAnElementWithAFindingIsNotSeenAndTheSnapshotsContentIsInstead() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var near = element("near", "minecraft:stone", new Position(0, 0, 0), new Position(0, 0, 0));
    var guarded =
        element("guarded", "minecraft:stone", new Position(2, 0, 0), new Position(2, 0, 0));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(post, near, guarded),
            List.of(),
            List.of(new Box(new Position(2, 0, 0), new Position(2, 0, 0))),
            List.of());

    CellPlanner.Planned planned = plan(site, AIR_ONLY, fenced(), fences(), List.of());

    // The protected stone sets no cell, so the fence's east sees the air the snapshot holds.
    assertEquals(List.of("AE5001 protected guarded"), described(planned));
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), AIR, STONE, "near"),
            write(new Position(1, 0, 0), AIR, fence(false, true), "post")),
        planned.cells());
  }

  @Test
  void theSeenContentOfACellSeveralElementsSetIsTheContentCompositionGivesIt() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var wall = element("wall", "minecraft:stone", new Position(2, 0, 0), new Position(2, 0, 0));
    Lowered.Composed clear = composed("clear", Map.of(new Position(2, 0, 0), UNOWNED_AIR));

    CellPlanner.Planned planned = predicted(fences(), AIR_ONLY, List.of(clear), post, wall);

    // The wall's stone is the content of the shared cell, and the clear's air loses
    // it, so the fence's east connects to the stone.
    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(
            write(new Position(1, 0, 0), AIR, fence(true, false), "post"),
            write(new Position(2, 0, 0), AIR, STONE, "wall")),
        planned.cells());
  }

  @Test
  void aConflictSetsNoContentSoItsNeighborSeesTheSnapshotsAndTheDesignIsStillBlocked() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var one = element("one", "minecraft:stone", new Position(2, 0, 0), new Position(2, 0, 0));
    var other = element("other", "minecraft:stone", new Position(2, 0, 0), new Position(2, 0, 0));

    CellPlanner.Planned planned =
        predicted(
            fences(), holding(Map.of(new Position(2, 0, 0), DIRT)), List.of(), post, one, other);

    // The contenders conflict. The fence connects to the stone they set and to
    // nothing the snapshot's dirt matches, and its default state has `east` true, so only the
    // snapshot's content, and neither the contenders' nor none, gives the `east` false it gets.
    assertEquals(
        List.of(new ConflictCell(new Position(2, 0, 0), List.of("one", "other"))),
        planned.conflicts());
    assertEquals(
        List.of(write(new Position(1, 0, 0), AIR, fence(false, false), "post")), planned.cells());
  }

  // A fence whose `east` and `west` are in place in the snapshot at x 1, with the rest of the cells
  // the snapshot holds the content given.
  private static StoredSnapshot fenceInPlace(Map<Position, Content> others) {
    var cells = new LinkedHashMap<>(others);
    cells.put(new Position(1, 0, 0), fence(false, false));

    return holding(cells);
  }

  @Test
  void aLoserCellInPlaceForTheWinnersPlannedContentWritesNothing() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    Lowered.Composed clear = composed("clear", Map.of(new Position(1, 0, 0), UNOWNED_AIR));
    // The fence sets `east` true and `west` false, and its neighbors, stone to the west and air to
    // the east, plan it with `east` false and `west` true, which the snapshot holds.
    var snapshot =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(1, 0, 0), fence(false, true)));

    CellPlanner.Planned planned = predicted(fences(), snapshot, List.of(clear), post);

    // The clear's cell is in place when it holds its source's planned content, and
    // not its raw content.
    assertEquals(
        List.of("AE5007 nothing_written clear", "AE5007 nothing_written post"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aCellOfAWinnerWhoseBlockTheRegistryDoesNotListIsNotPlannedAndNotAFault() {
    // The block pack gives `mod:cable` a rule, and the registry dump does not list the block.
    Map<String, Family> families =
        Map.of(
            "mod:cable",
            family(
                "mod:cable",
                Map.of("east", rule(Registry.Direction.EAST, any("minecraft:stone")))));
    var cable = element("cable", "mod:cable", new Position(1, 0, 0), new Position(1, 0, 0));
    Lowered.Composed clear = composed("clear", Map.of(new Position(1, 0, 0), UNOWNED_AIR));

    CellPlanner.Planned planned = predicted(families, AIR_ONLY, List.of(clear), cable);

    // The winner is refused at its own name, and the clear it beats has no finding.
    assertEquals(List.of("AE5001 unlisted_block cable"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aProtectedWinnerOfASharedCellIsNotSeenAndTheSnapshotsContentIsInstead() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    var guarded =
        element("guarded", "minecraft:stone", new Position(2, 0, 0), new Position(2, 0, 0));
    Lowered.Composed clear = composed("clear", Map.of(new Position(2, 0, 0), UNOWNED_AIR));
    // The fence is in place only when its east is false, which the snapshot's dirt gives it and
    // the stone the protected winner sets would not.
    var snapshot = fenceInPlace(Map.of(new Position(2, 0, 0), DIRT));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(post, guarded),
            List.of(clear.element()),
            List.of(new Box(new Position(2, 0, 0), new Position(2, 0, 0))),
            List.of());

    CellPlanner.Planned planned = plan(site, snapshot, fenced(), fences(), List.of(clear));

    // The winner has a finding, so it sets no cell and the fence's east sees the dirt.
    assertEquals(
        List.of(
            "AE5001 protected clear", "AE5001 protected guarded", "AE5007 nothing_written post"),
        described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aCellOnlyAnExtensionElementWithAFindingSetsIsNotSeenAndTheSnapshotsContentIsInstead() {
    var post = element("post", FENCE, new Position(1, 0, 0), new Position(1, 0, 0));
    Lowered.Composed rail =
        composed("rail", Map.of(new Position(2, 0, 0), owned("rail", "minecraft:stone", Map.of())));
    var snapshot = fenceInPlace(Map.of(new Position(2, 0, 0), DIRT));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(post),
            List.of(rail.element()),
            List.of(new Box(new Position(2, 0, 0), new Position(2, 0, 0))),
            List.of());

    CellPlanner.Planned planned = plan(site, snapshot, fenced(), fences(), List.of(rail));

    // The rail is protected, so it sets no cell and the fence's east sees the dirt, not its stone.
    assertEquals(
        List.of("AE5007 nothing_written post", "AE5001 protected rail"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anExtensionElementsCellIsPredictedOverThePropertyItsPartSetsAndIsSeenByItsNeighbors() {
    var post = element("post", "minecraft:stone", new Position(0, 0, 0), new Position(0, 0, 0));
    var end = element("end", FENCE, new Position(3, 0, 0), new Position(3, 0, 0));
    Lowered.Composed rail =
        composed(
            "rail",
            Map.of(
                new Position(1, 0, 0), owned("rail", FENCE, Map.of("west", "false")),
                new Position(2, 0, 0), owned("rail", "minecraft:stone", Map.of())));

    CellPlanner.Planned planned = predicted(fences(), AIR_ONLY, List.of(rail), post, end);

    // The rail's fence connects west to the stone `post` sets, whatever its part
    // sets, and east to its own stone, which the fence `end` connects to as well.
    var owner = new PlanCell.Owner("rail", new PlanCell.Role("fixture.shapes:body", "body", false));

    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), AIR, STONE, "post"),
            new WriteCell(
                new Position(1, 0, 0), AIR, fence(true, true), Optional.of(owner), List.of()),
            new WriteCell(new Position(2, 0, 0), AIR, STONE, Optional.of(owner), List.of()),
            write(new Position(3, 0, 0), AIR, fence(false, true), "end")),
        planned.cells());
  }

  @Test
  void aPredictionKeepsTheDefaultPayloadOfABlockWithABlockEntity() {
    var snapshot = holding(Map.of(new Position(1, 0, 0), STONE));
    var chest = element("chest", "minecraft:chest", new Position(0, 0, 0), new Position(0, 0, 0));
    Map<String, Family> families =
        Map.of(
            "minecraft:chest",
            family(
                "minecraft:chest",
                CHEST_PAYLOAD,
                Map.of("east", rule(Registry.Direction.EAST, any("minecraft:stone")))));

    assertEquals(
        List.of(
            write(
                new Position(0, 0, 0),
                AIR,
                new Content.WithPayload("minecraft:chest", Map.of("east", "true"), CHEST_PAYLOAD),
                "chest")),
        cells(predicted(families, snapshot, List.of(), chest)));
  }
}
