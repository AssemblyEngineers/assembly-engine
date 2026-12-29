package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.side;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.slab;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins wall-post prediction and the findings for unknown shapes and unsettled neighbors.
class WallPostCellPlannerTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  private static final String WALL = "minecraft:cobblestone_wall";

  private static final String TORCH = "minecraft:torch";

  private static final Post UP = new Post("up", "true", "false");

  private static final String TRAPDOOR = "minecraft:oak_trapdoor";

  // A block whose faces follow a property that the plan cannot settle.
  private static Content trapdoor() {
    return new Content.Plain(TRAPDOOR, Map.of("half", "bottom"));
  }

  // The sturdy registry with a wall, whose `up` is true or false and whose sides are each `none`,
  // `low` or `tall`, a torch and a trapdoor whose sturdy face follows its `half`. The wall's
  // default state is raised with no side connected.
  private static Registry walled() {
    var blocks = new LinkedHashMap<>(sturdy().blocks());
    List<String> shapes = List.of("none", "low", "tall");
    blocks.put(
        WALL,
        RegistryFixtures.family(
            new Registry.States(
                Map.of(
                    "up", List.of("true", "false"),
                    "north", shapes,
                    "south", shapes,
                    "west", shapes,
                    "east", shapes),
                Map.of(
                    "up", "true", "north", "none", "south", "none", "west", "none", "east",
                    "none"))));
    blocks.put(TORCH, RegistryFixtures.family(new Registry.States(Map.of(), Map.of())));
    blocks.put(
        TRAPDOOR,
        RegistryFixtures.family(
            new Registry.States(Map.of("half", List.of("top", "bottom")), Map.of("half", "bottom")),
            new Registry.Traits(
                false,
                List.of(),
                List.of(),
                List.of(
                    new Registry.FaceRule(
                        List.of(Registry.Direction.DOWN), Map.of("half", "bottom"))),
                false,
                false)));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The wall's family, whose post is `up` and whose four sides connect `low` to a wall or stone,
  // and the torch's family, which raises a post.
  private static Map<String, Family> walls() {
    var rules = new TreeMap<String, Connection>();

    for (Registry.Direction side :
        List.of(
            Registry.Direction.NORTH,
            Registry.Direction.SOUTH,
            Registry.Direction.WEST,
            Registry.Direction.EAST)) {
      rules.put(
          side(side),
          new Connection(side, "low", "none", List.of(any(WALL), any("minecraft:stone"))));
    }

    return Map.of(
        WALL, posted(WALL, rules, UP, false),
        TORCH, posted(TORCH, Map.of(), true));
  }

  // A block pack family of the block with the connection rules, the post and `raises_post`.
  private static Family posted(String block, Map<String, Connection> rules, boolean raisesPost) {
    return posted(
        block,
        rules,
        new Family.Behavior(new TreeMap<>(rules), Optional.empty(), Optional.empty(), raisesPost));
  }

  private static Family posted(
      String block, Map<String, Connection> rules, Post post, boolean raisesPost) {
    return posted(
        block,
        rules,
        new Family.Behavior(new TreeMap<>(rules), Optional.empty(), Optional.of(post), raisesPost));
  }

  private static Family posted(
      String block, Map<String, Connection> rules, Family.Behavior behavior) {
    var mask = new Mask(List.copyOf(new TreeSet<>(rules.keySet())), List.of(), List.of());
    var writes = new Family.Writes(Optional.empty(), mask, List.of(), List.of());

    return family(block, writes, behavior);
  }

  // A wall with its post raised or not and the shape of each side, `-` for `none` and `L` for
  // `low`, in the order north, south, west, east.
  private static Content wall(boolean up, String sides) {
    var shapes = new ArrayList<String>();

    for (int i = 0; i < sides.length(); i++) {
      shapes.add(sides.charAt(i) == 'L' ? "low" : "none");
    }

    return new Content.Plain(
        WALL,
        Map.of(
            "up", String.valueOf(up),
            "north", shapes.get(0),
            "south", shapes.get(1),
            "west", shapes.get(2),
            "east", shapes.get(3)));
  }

  // The plan of the elements against the walled registry and the wall families.
  private static CellPlanner.Planned walled(StoredSnapshot snapshot, Site.Element... elements) {
    return predicted(walled(), walls(), snapshot, List.of(), elements);
  }

  // The `up` each write cell of a plan with no finding but the physical rule's holds, by its cell.
  private static Map<Position, String> ups(CellPlanner.Planned planned) {
    var ups = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);

    for (WriteCell cell : cells(planned)) {
      ups.put(cell.at(), cell.to().properties().get("up"));
    }

    return ups;
  }

  // The findings of `AE5270` of a plan, as `described` gives them.
  private static List<String> untold(CellPlanner.Planned planned) {
    return described(planned).stream().filter(found -> found.startsWith("AE5270 ")).toList();
  }

  @Test
  void aStraightRunLowersItsPostUnderAirAndAnEndACornerAndALoneWallRaiseIt() {
    var run = element("run", WALL, new Position(1, 1, 1), new Position(4, 1, 1));
    var leg = element("leg", WALL, new Position(1, 1, 5), new Position(3, 1, 5));
    var arm = element("arm", WALL, new Position(1, 1, 6), new Position(1, 1, 7));
    var lone = element("lone", WALL, new Position(10, 1, 10), new Position(10, 1, 10));

    Map<Position, Content> to = new TreeMap<>(Coordinates.BOTTOM_UP);

    for (WriteCell cell : cells(walled(AIR_ONLY, run, leg, arm, lone))) {
      to.put(cell.at(), cell.to());
    }

    // An end, the corner at x 1 z 5, and the lone wall, which connects on no side,
    // are not lined. The cells between are lined under air.
    assertEquals(
        Map.ofEntries(
            Map.entry(new Position(1, 1, 1), wall(true, "---L")),
            Map.entry(new Position(2, 1, 1), wall(false, "--LL")),
            Map.entry(new Position(3, 1, 1), wall(false, "--LL")),
            Map.entry(new Position(4, 1, 1), wall(true, "--L-")),
            Map.entry(new Position(1, 1, 5), wall(true, "-L-L")),
            Map.entry(new Position(2, 1, 5), wall(false, "--LL")),
            Map.entry(new Position(3, 1, 5), wall(true, "--L-")),
            Map.entry(new Position(1, 1, 6), wall(false, "LL--")),
            Map.entry(new Position(1, 1, 7), wall(true, "L---")),
            Map.entry(new Position(10, 1, 10), wall(true, "----"))),
        to);
  }

  @Test
  void aLinedWallTakesItsPostFromTheBlockAboveIt() {
    var run = element("run", WALL, new Position(1, 1, 1), new Position(3, 1, 1));
    var middle = new Position(2, 1, 1);
    Map<Content, String> expected =
        Map.of(
            // Stone and a bottom slab are sturdy down.
            STONE,
            "false",
            slab("bottom"),
            "false",
            slab("double"),
            "false",
            // The torch's family raises a post.
            new Content.Plain(TORCH, Map.of()),
            "true",
            // Air is free.
            AIR,
            "false");

    expected.forEach((above, up) ->
        assertEquals(
            up,
            ups(walled(holding(Map.of(new Position(2, 2, 1), above)), run)).get(middle),
            above.toString()));
  }

  @Test
  void aWallUnderARaisedWallIsRaised() {
    var run = element("run", WALL, new Position(1, 1, 1), new Position(3, 1, 1));
    // A lone wall, which the design sets and which is raised, and one the snapshot holds raised.
    var lone = element("lone", WALL, new Position(2, 2, 1), new Position(2, 2, 1));
    var held = holding(Map.of(new Position(2, 2, 1), wall(true, "----")));

    assertEquals("true", ups(walled(AIR_ONLY, run, lone)).get(new Position(2, 1, 1)));
    assertEquals("true", ups(walled(held, run)).get(new Position(2, 1, 1)));
  }

  @Test
  void aWallUnderALoweredWallIsLoweredByATallRunAndRaisedByArmsAcrossIt() {
    var run = element("run", WALL, new Position(1, 1, 2), new Position(3, 1, 2));
    var middle = new Position(2, 1, 2);
    var over = new Position(2, 2, 2);
    var along = element("along", WALL, new Position(1, 2, 2), new Position(3, 2, 2));
    var across = element("across", WALL, new Position(2, 2, 1), new Position(2, 2, 3));
    var bare = holding(Map.of(over, wall(false, "----")));
    var half = holding(Map.of(over, wall(false, "---L")));

    // A lowered wall along the run has arms over both the run's sides, which are
    // tall, so the post is lowered; one across it has arms over neither, which cover the post's
    // middle and raise it; one with an arm over one side only raises it too; and one with no arm
    // covers nothing.
    assertEquals("false", ups(walled(AIR_ONLY, run, along)).get(middle));
    assertEquals("false", ups(walled(AIR_ONLY, run, along)).get(over));
    assertEquals("true", ups(walled(AIR_ONLY, run, across)).get(middle));
    assertEquals("false", ups(walled(AIR_ONLY, run, across)).get(over));
    assertEquals("true", ups(walled(half, run)).get(middle));
    assertEquals("false", ups(walled(bare, run)).get(middle));
  }

  @Test
  void onlyBlocksWithAPostRuleGetPostFindings() {
    var edge = new Position(15, 1, 1);
    var plain = new Position(15, 1, 3);
    var wall = element("wall", WALL, edge, edge);
    var stone = element("stone", PlanData.STONE.block(), plain, plain);

    var planned = walled(AIR_ONLY, stone, wall);
    assertEquals(List.of("AE5270 unknown_neighbor wall"), untold(planned));
    assertEquals(List.of(edge, plain), planned.cells().stream().map(WriteCell::at).toList());

    var withoutRule = predicted(walled(), Map.of(), AIR_ONLY, List.of(), stone, wall);
    assertEquals(List.of(), untold(withoutRule));
    assertEquals(List.of(edge, plain), withoutRule.cells().stream().map(WriteCell::at).toList());
  }

  @Test
  void aWallWithASideOrALinedWallWithACellAboveTheSnapshotDoesNotGiveKeepsItsPostAndBlocks() {
    // The cell east of x 15 is in a chunk the snapshot does not hold, and the snapshot's layers
    // end at y 15.
    var edge = element("edge", WALL, new Position(14, 1, 1), new Position(15, 1, 1));
    var top = element("top", WALL, new Position(1, 15, 1), new Position(3, 15, 1));

    CellPlanner.Planned planned = walled(AIR_ONLY, edge, top);

    // The cells stay in the plan, those the rule cannot
    // tell at the design's raised post. The end at x 14 is not lined and is raised.
    assertEquals(
        List.of("AE5270 unknown_neighbor edge", "AE5270 unknown_neighbor top"), untold(planned));

    var ups = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    planned.cells().forEach(cell -> ups.put(cell.at(), cell.to().properties().get("up")));

    assertEquals(
        Map.of(
            new Position(14, 1, 1), "true",
            new Position(15, 1, 1), "true",
            new Position(1, 15, 1), "true",
            new Position(2, 15, 1), "true",
            new Position(3, 15, 1), "true"),
        ups);
    assertEquals(
        wall(true, "--LL"),
        planned.cells().stream()
            .filter(cell -> cell.at().equals(new Position(2, 15, 1)))
            .findFirst()
            .orElseThrow()
            .to());
  }

  @Test
  void aWallUnderARaisedWallTellsItsPostThoughASideIsUnknown() {
    var edge = element("edge", WALL, new Position(15, 1, 1), new Position(15, 1, 1));
    var held = holding(Map.of(new Position(15, 2, 1), wall(true, "----")));

    // The raised end comes first, so the untold check finds nothing.
    assertEquals(Map.of(new Position(15, 1, 1), "true"), ups(walled(held, edge)));
  }

  @Test
  void aLinedWallUnderABlockWhoseShapeTheDumpDoesNotGiveKeepsItsPostAndBlocks() {
    var run = element("run", WALL, new Position(1, 1, 1), new Position(3, 1, 1));
    var end = element("end", WALL, new Position(8, 1, 1), new Position(9, 1, 1));
    var snapshot =
        holding(
            Map.of(
                new Position(2, 2, 1), PlanData.lantern(false),
                new Position(9, 2, 1), slab("top")));

    CellPlanner.Planned planned = walled(snapshot, run, end);

    // A lantern is neither free nor sturdy down and raises no post. The
    // end under the top slab is not lined, so the rule tells it.
    assertEquals(List.of("AE5270 unknown_shape run"), untold(planned));
    assertEquals(
        wall(true, "--LL"),
        planned.cells().stream()
            .filter(cell -> cell.at().equals(new Position(2, 1, 1)))
            .findFirst()
            .orElseThrow()
            .to());
  }

  @Test
  void aPostTheRegistryDoesNotGiveTheBlockIsNotPredicted() {
    var blocks = new LinkedHashMap<>(walled().blocks());
    List<String> shapes = List.of("none", "low", "tall");
    blocks.put(
        WALL,
        RegistryFixtures.family(
            new Registry.States(
                Map.of(
                    "up", List.of("true", "raised"),
                    "north", shapes,
                    "south", shapes,
                    "west", shapes,
                    "east", shapes),
                Map.of(
                    "up", "true", "north", "none", "south", "none", "west", "none", "east",
                    "none"))));

    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var run = element("run", WALL, new Position(1, 1, 1), new Position(3, 1, 1));
    var top = element("top", WALL, new Position(1, 15, 1), new Position(3, 15, 1));

    CellPlanner.Planned planned = predicted(registry, walls(), AIR_ONLY, List.of(), run, top);

    // The post rule does not apply when `false` is not among `up`'s values, so the
    // middle keeps the design's post and the top run finds nothing.
    assertEquals(List.of(), untold(planned));
    assertEquals("true", ups(planned).get(new Position(2, 1, 1)));
  }

  // Two walls with stone between them at y 1, and the walls above them with a lowered wall between,
  // its arms along the course, at y 2 (the layout of review 422 of #412).
  private static Map<Position, Content> course() {
    return Map.of(
        new Position(1, 1, 1), wall(true, "---L"),
        new Position(2, 1, 1), STONE,
        new Position(3, 1, 1), wall(true, "--L-"),
        new Position(1, 2, 1), wall(true, "---L"),
        new Position(2, 2, 1), wall(false, "--LL"),
        new Position(3, 2, 1), wall(true, "--L-"));
  }

  @Test
  void aLinedWallUnderAnUnsetWallWithAWriteBesideItIsUnsettled() {
    var middle = element("middle", WALL, new Position(2, 1, 1), new Position(2, 1, 1));
    var gap = element("gap", "minecraft:air", new Position(3, 2, 1), new Position(3, 2, 1));

    CellPlanner.Planned planned = walled(holding(course()), middle, gap);

    // Clearing the wall beside the lowered wall makes it an end, which the game
    // raises, and its shape update then reaches `middle` from above. The cell keeps
    // the post the rule tells from the snapshot, lowered under arms along the course.
    assertEquals(List.of("AE5270 unsettled_neighbor middle"), untold(planned));
    assertEquals(
        "false",
        planned.cells().stream()
            .filter(cell -> cell.at().equals(new Position(2, 1, 1)))
            .findFirst()
            .orElseThrow()
            .to()
            .properties()
            .get("up"));
  }

  @Test
  void aLinedWallUnderAnUnsetWallWithNoWriteNearItIsTold() {
    var middle = element("middle", WALL, new Position(2, 1, 1), new Position(2, 1, 1));
    // The cell itself is a write and does not count, and neither does a cell two steps off.
    var far = element("far", "minecraft:stone", new Position(6, 2, 1), new Position(6, 2, 1));

    CellPlanner.Planned planned = walled(holding(course()), middle, far);

    assertEquals(List.of(), untold(planned));
    assertEquals("false", ups(planned).get(new Position(2, 1, 1)));
  }

  @Test
  void aWriteReachesTheWallAboveFromItsSidesAndFromAboveAndThroughBlocksWhoseFacesCanChange() {
    var middle = element("middle", WALL, new Position(2, 1, 1), new Position(2, 1, 1));
    var next = new Position(3, 2, 1);
    var beyond = element("beyond", "minecraft:stone", new Position(4, 2, 1), new Position(4, 2, 1));
    var above = element("above", "minecraft:stone", new Position(2, 3, 1), new Position(2, 3, 1));
    var low = element("low", "minecraft:stone", new Position(3, 2, 2), new Position(3, 2, 2));
    var snapshot = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    snapshot.putAll(course());

    // The cell beside the lowered wall is a wall, which the game recomputes, but a wall's new arm
    // or post does not change the arm of the wall beside it.
    assertEquals(List.of(), untold(walled(holding(snapshot), middle, beyond)));

    // A wall above the lowered wall is worked out again, post and all, and passes its post down.
    var stacked = new TreeMap<Position, Content>(snapshot);
    stacked.put(new Position(2, 3, 1), wall(true, "----"));
    var besideStacked =
        element("top", "minecraft:stone", new Position(3, 3, 1), new Position(3, 3, 1));

    assertEquals(
        List.of("AE5270 unsettled_neighbor middle"),
        untold(walled(holding(stacked), middle, besideStacked)));

    // A trapdoor's faces depend on its state, so a write next to it reaches the wall through it.
    snapshot.put(next, trapdoor());

    assertEquals(
        List.of("AE5270 unsettled_neighbor middle"),
        untold(walled(holding(snapshot), middle, beyond)));

    // Nothing beside a slab changes its type, so a write beyond one reaches nothing.
    snapshot.put(next, slab("bottom"));

    assertEquals(List.of(), untold(walled(holding(snapshot), middle, beyond)));

    // Stone shows the same faces in every state, so a write beyond it reaches nothing.
    snapshot.put(next, STONE);

    assertEquals(List.of(), untold(walled(holding(snapshot), middle, beyond)));

    // The cell above the lowered wall is next to it, but a cell next to the stone only is not
    // joined to it.
    assertEquals(
        List.of("AE5270 unsettled_neighbor middle"),
        untold(walled(holding(snapshot), middle, above)));
    assertEquals(List.of(), untold(walled(holding(snapshot), middle, low)));
  }

  @Test
  void aWallThatIsNotLinedIsRaisedWhateverTheWallAboveItDoes() {
    // The snapshot holds a wall west of the cell and none east, so the cell is an end.
    var snapshot = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    snapshot.putAll(course());
    snapshot.remove(new Position(3, 1, 1));
    var middle = element("middle", WALL, new Position(2, 1, 1), new Position(2, 1, 1));
    var gap = element("gap", "minecraft:air", new Position(3, 2, 1), new Position(3, 2, 1));

    CellPlanner.Planned planned = walled(holding(snapshot), middle, gap);

    assertEquals(List.of(), untold(planned));
    assertEquals("true", ups(planned).get(new Position(2, 1, 1)));
  }

  @Test
  void aWallTheDesignSetsAboveALinedWallIsASetCellAndNotUnsettled() {
    var middle = element("middle", WALL, new Position(2, 1, 1), new Position(2, 1, 1));
    var gap = element("gap", "minecraft:air", new Position(3, 2, 1), new Position(3, 2, 1));
    var over = element("over", WALL, new Position(2, 2, 1), new Position(2, 2, 1));

    CellPlanner.Planned planned = walled(holding(course()), middle, gap, over);

    // The lowered wall of the snapshot is replaced by the design's wall, a set cell,
    // which the plan holds at its planned content, so it is not an unset cell that a write
    // beside it changes; the wall under it, under a raised end, is raised.
    assertEquals(List.of(), untold(planned));
    assertEquals(
        "true",
        planned.cells().stream()
            .filter(cell -> cell.at().equals(new Position(2, 1, 1)))
            .findFirst()
            .orElseThrow()
            .to()
            .properties()
            .get("up"));
  }

  @Test
  void aWallBesideAnUnsetBlockWhoseFacesDependOnItsStateIsUnsettledUnlessTheDesignSetsIt() {
    var run = element("run", WALL, new Position(1, 1, 2), new Position(1, 1, 2));
    var beside = new Position(2, 1, 2);
    var held = element("held", TRAPDOOR, beside, beside, true);

    // The game changes a stair's shape, and with it the faces it shows the wall,
    // when a stair beside it changes. The trapdoor stands for a block whose faces follow its state
    // and that the plan cannot settle.
    assertEquals(
        List.of("AE5270 unsettled_neighbor run"),
        untold(walled(holding(Map.of(beside, trapdoor())), run)));

    // Stone shows the same faces in every state.
    assertEquals(List.of(), untold(walled(holding(Map.of(beside, STONE)), run)));

    // A cell the design sets is a set cell, which the plan holds at the content it sets.
    assertEquals(List.of(), untold(walled(holding(Map.of(beside, trapdoor())), run, held)));
  }

  @Test
  void anElementGetsEachCauseOfAWallPostOnce() {
    // The run's last cell has a side in a chunk the snapshot does not read, a lined cell has a
    // lantern above it, and another has a trapdoor beside it.
    var run = element("run", WALL, new Position(8, 1, 1), new Position(15, 1, 1));
    var snapshot =
        holding(
            Map.of(
                new Position(10, 2, 1), PlanData.lantern(false),
                new Position(12, 1, 2), trapdoor()));

    CellPlanner.Planned planned = walled(snapshot, run);

    // One finding for each cause, at the one element.
    assertEquals(
        List.of(
            "AE5270 unknown_neighbor run",
            "AE5270 unknown_shape run",
            "AE5270 unsettled_neighbor run"),
        untold(planned));
  }

  @Test
  void anUnknownSideAndAnUnsettledSideBothGiveFindingsForTheSameCell() {
    var edge = element("edge", WALL, new Position(15, 1, 1), new Position(15, 1, 1));
    var snapshot = holding(Map.of(new Position(15, 1, 2), trapdoor()));

    CellPlanner.Planned planned = walled(snapshot, edge);

    assertEquals(
        List.of("AE5270 unknown_neighbor edge", "AE5270 unsettled_neighbor edge"), untold(planned));
  }

  @Test
  void predictingThePostPreservesThePayloadAndThePredictedSides() {
    var payload = "e30=";
    var families = new LinkedHashMap<>(walls());
    Family original = families.get(WALL);
    families.put(
        WALL,
        family(
            WALL,
            new Family.Writes(
                Optional.of(payload), original.mask(), original.merge(), original.designSet()),
            original.behavior()));

    var blocks = new LinkedHashMap<>(walled().blocks());
    Registry.Family wallBlock = blocks.get(WALL);
    blocks.put(WALL, RegistryFixtures.family(wallBlock.states(), RegistryFixtures.blockEntity()));

    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var run = element("run", WALL, new Position(1, 1, 1), new Position(3, 1, 1));

    CellPlanner.Planned planned = predicted(registry, families, AIR_ONLY, List.of(), run);

    assertEquals(
        new Content.WithPayload(WALL, wall(false, "--LL").properties(), payload),
        planned.cells().get(1).to());
  }
}
