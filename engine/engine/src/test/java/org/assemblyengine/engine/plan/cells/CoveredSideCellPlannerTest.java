package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.side;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.slab;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Pins the covered value of a side that connects, from what stands above the cell.
class CoveredSideCellPlannerTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  private static final String WALL = "minecraft:cobblestone_wall";

  private static final String TORCH = "minecraft:torch";

  private static final Post UP = new Post("up", "true", "false");

  private static final List<Registry.Direction> SIDES =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);

  // The sturdy registry with a wall whose sides are each one of the values, and a torch.
  private static Registry walled(List<String> shapes) {
    var blocks = new LinkedHashMap<>(sturdy().blocks());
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
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static Registry walled() {
    return walled(List.of("none", "low", "tall"));
  }

  // The wall's family, whose sides connect to a wall or stone, with `covered` `tall` when given.
  private static Map<String, Family> walls(@Nullable String covered) {
    var rules = new TreeMap<String, Connection>();
    for (Registry.Direction direction : SIDES) {
      rules.put(
          side(direction),
          new Connection(
              direction,
              "low",
              "none",
              List.of(any(WALL), any("minecraft:stone")),
              Optional.ofNullable(covered)));
    }

    var mask = new Mask(List.copyOf(rules.keySet()), List.of(), List.of());
    var writes = new Family.Writes(Optional.empty(), mask, List.of(), List.of());
    var behavior = new Family.Behavior(rules, Optional.empty(), Optional.of(UP), false);
    return Map.of(WALL, family(WALL, writes, behavior));
  }

  private static Map<String, Family> walls() {
    return walls("tall");
  }

  // The sides of each cell the plan writes a wall in, north, south, west and east, as `-`, `L` and
  // `T` for `none`, `low` and `tall`.
  private static Map<Position, String> sides(
      Registry registry,
      Map<String, Family> families,
      StoredSnapshot snapshot,
      Site.Element... elements) {
    var sides = new LinkedHashMap<Position, String>();
    // The post rule blocks under a lantern and at the snapshot's top, which is not what these
    // tests read, so the findings are not checked here.
    for (WriteCell cell : predicted(registry, families, snapshot, List.of(), elements).cells()) {
      if (cell.to().block().equals(WALL)) {
        sides.put(cell.at(), shapes(cell.to()));
      }
    }
    return sides;
  }

  private static Map<Position, String> sides(StoredSnapshot snapshot, Site.Element... elements) {
    return sides(walled(), walls(), snapshot, elements);
  }

  private static String shapes(Content content) {
    var shapes = new StringBuilder();
    for (Registry.Direction direction : SIDES) {
      String value = content.properties().get(side(direction));
      shapes.append(
          switch (value) {
            case "none" -> "-";
            case "low" -> "L";
            default -> "T";
          });
    }
    return shapes.toString();
  }

  private static Site.Element run(String name, Position from, Position to) {
    return element(name, WALL, from, to);
  }

  // A run along x from x 1 to x 3 at y 1 and z 2.
  private static Site.Element lower() {
    return run("lower", new Position(1, 1, 2), new Position(3, 1, 2));
  }

  @Test
  void aWallUnderAWallThatRunsTheSameWayIsTallAndTheUpperOneLow() {
    var upper = run("upper", new Position(1, 2, 2), new Position(3, 2, 2));

    Map<Position, String> sides = sides(AIR_ONLY, lower(), upper);

    assertEquals("---T", sides.get(new Position(1, 1, 2)));
    assertEquals("--TT", sides.get(new Position(2, 1, 2)));
    assertEquals("--T-", sides.get(new Position(3, 1, 2)));
    assertEquals("--LL", sides.get(new Position(2, 2, 2)));
  }

  @Test
  void aWallAboveCoversOnlyTheSidesItHoldsItself() {
    // One that crosses the run has arms north and south, none over the run's sides.
    var across = run("across", new Position(2, 2, 1), new Position(2, 2, 3));
    assertEquals("--LL", sides(AIR_ONLY, lower(), across).get(new Position(2, 1, 2)));

    // One that ends over the middle cell has an arm east only.
    var ending = run("ending", new Position(2, 2, 2), new Position(3, 2, 2));
    assertEquals("--LT", sides(AIR_ONLY, lower(), ending).get(new Position(2, 1, 2)));

    // A stored wall is read as it is, so only the side it holds covers.
    var held = holding(Map.of(new Position(2, 2, 2), wall("none", "low")));
    assertEquals("--LT", sides(held, lower()).get(new Position(2, 1, 2)));
  }

  @Test
  void aWallUnderAFullBottomFaceIsTallAndUnderAnythingElseLow() {
    var above = new Position(2, 2, 2);
    var middle = new Position(2, 1, 2);

    Map<Content, String> expected =
        Map.of(
            STONE,
            "--TT",
            slab("bottom"),
            "--TT",
            slab("double"),
            "--TT",
            slab("top"),
            "--LL",
            new Content.Plain(TORCH, Map.of()),
            "--LL",
            PlanData.lantern(false),
            "--LL",
            AIR,
            "--LL");

    expected.forEach((content, shapes) ->
        assertEquals(
            shapes,
            sides(holding(Map.of(above, content)), lower()).get(middle),
            content.toString()));

    // A cell the design sets above counts as the snapshot's does.
    var lid = element("lid", "minecraft:stone", above, above);
    assertEquals("--TT", sides(AIR_ONLY, lower(), lid).get(middle));
  }

  @Test
  void aSideThatDoesNotConnectStaysNoneUnderAFullBlock() {
    var lid = element("lid", "minecraft:stone", new Position(2, 2, 2), new Position(2, 2, 2));

    assertEquals("--TT", sides(AIR_ONLY, lower(), lid).get(new Position(2, 1, 2)));
  }

  @Test
  void anUnknownCellAboveCoversNothing() {
    // The snapshot's layers end at y 15.
    var top = run("top", new Position(1, 15, 2), new Position(3, 15, 2));

    assertEquals("--LL", sides(AIR_ONLY, top).get(new Position(2, 15, 2)));
  }

  @Test
  void aCoveredValueTheDumpDoesNotGiveTheBlockLeavesTheSideConnected() {
    var lid = element("lid", "minecraft:stone", new Position(2, 2, 2), new Position(2, 2, 2));
    Registry registry = walled(List.of("none", "low"));

    assertEquals(
        "--LL", sides(registry, walls(), AIR_ONLY, lower(), lid).get(new Position(2, 1, 2)));
  }

  @Test
  void aRuleWithoutCoveredStaysConnectedUnderAFullBlock() {
    var lid = element("lid", "minecraft:stone", new Position(2, 2, 2), new Position(2, 2, 2));

    assertEquals(
        "--LL", sides(walled(), walls(null), AIR_ONLY, lower(), lid).get(new Position(2, 1, 2)));
  }

  @Test
  void coveredSidesLeaveThePostAsItIs() {
    var upper = run("upper", new Position(1, 2, 2), new Position(3, 2, 2));
    var across = run("across", new Position(2, 2, 1), new Position(2, 2, 3));

    for (Site.Element above : List.of(upper, across)) {
      var covered = cells(predicted(walled(), walls(), AIR_ONLY, List.of(), lower(), above));
      var plain = cells(predicted(walled(), walls(null), AIR_ONLY, List.of(), lower(), above));

      assertEquals(posts(plain), posts(covered), above.name());
    }
  }

  // The wall that crosses the run is itself under a wall, so its arms are tall, and they count for
  // the post of the wall below as low ones do.
  @Test
  void aTallArmAboveCountsForThePostBelowIt() {
    var across = run("across", new Position(2, 2, 1), new Position(2, 2, 3));
    var roof = run("roof", new Position(2, 3, 1), new Position(2, 3, 3));

    var planned = cells(predicted(walled(), walls(), AIR_ONLY, List.of(), lower(), across, roof));

    assertEquals("true", posts(planned).get(new Position(2, 1, 2)));
  }

  private static Map<Position, String> posts(List<WriteCell> cells) {
    var posts = new LinkedHashMap<Position, String>();
    for (WriteCell cell : cells) {
      posts.put(cell.at(), cell.to().properties().get("up"));
    }
    return posts;
  }

  // Each cell of a column is worked out from the cell above it once. A prediction that worked the
  // cell above out twice would read the design about 2 to the 16th times for this column.
  @Test
  void aTallColumnOfWallsReadsTheCellsAboveItOnce() {
    var column = new HashSet<Position>();
    for (int y = 0; y < 16; y++) {
      column.add(new Position(2, y, 2));
      column.add(new Position(3, y, 2));
    }

    var reads = new AtomicInteger();
    var families = walls().get(WALL);
    var declarations =
        new FamilyDeclarations(
            Map.of(),
            Map.of(WALL, families.connections()),
            Map.of(),
            Map.of(WALL, UP),
            java.util.Set.of(),
            Map.of(),
            Map.of());
    var prediction =
        new CellPrediction(
            walled(),
            declarations,
            new SnapshotView(AIR_ONLY),
            at -> {
              reads.incrementAndGet();
              return column.contains(at) ? Optional.of(wall("none", "none")) : Optional.empty();
            });

    Content bottom = prediction.planned(new Position(2, 0, 2), wall("none", "none"));

    assertEquals("---T", shapes(bottom));
    assertTrue(reads.get() < 16 * 32, "reads of the design: " + reads);
  }

  private static Content wall(String west, String east) {
    return new Content.Plain(
        WALL, Map.of("up", "true", "north", "none", "south", "none", "west", west, "east", east));
  }
}
