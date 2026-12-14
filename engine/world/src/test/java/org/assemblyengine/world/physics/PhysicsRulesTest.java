package org.assemblyengine.world.physics;

import static org.assemblyengine.world.WorldData.AIR;
import static org.assemblyengine.world.WorldData.DIRT;
import static org.assemblyengine.world.WorldData.STONE;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.WorldData;
import org.junit.jupiter.api.Test;

/// Pins the gravity rule and the leaf rule: which falling cells are unsupported, which leaves
/// decay, which of them a plan is blamed for, and which element each is attributed to.
class PhysicsRulesTest {
  // The cells of a world are known inside this cube and unknown outside it, as a snapshot's are.
  private static final long LOW = 0;
  private static final long HIGH = 31;
  private static final long LEAF_LEVEL = 5;
  private static final long NEIGHBORING_LEAF_LEVEL = 6;

  private static final Content SAND = new Content.Plain("minecraft:sand", Map.of());
  private static final Content LOG = new Content.Plain("minecraft:oak_log", Map.of("axis", "y"));
  private static final Content LEAF = leaf("false");
  private static final Content KEPT = leaf("true");

  private static final Map<String, Physics> PHYSICS =
      Map.of(
          "minecraft:sand",
          new Physics(Physics.Role.FALLS, Map.of()),
          "minecraft:oak_log",
          new Physics(Physics.Role.LOG, Map.of()),
          "minecraft:oak_leaves",
          new Physics(Physics.Role.LEAF, Map.of("persistent", "true")));

  private static final Content GRASS = new Content.Plain("minecraft:grass", Map.of());

  // The dump lists air, stone and dirt, which are not replaceable, and short grass, which is. It
  // does not list the fluids and fire, so the rule reads those by their block, as the contract
  // says.
  private static final Registry REGISTRY = registry();

  private static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());
    var blocks = new LinkedHashMap<>(WorldData.registry().blocks());
    blocks.put(
        "minecraft:grass",
        RegistryFixtures.family(
            none, new Registry.Traits(false, List.of(), List.of(), List.of(), true, false)));
    blocks.put("minecraft:sand", RegistryFixtures.family(none));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // An oak leaf in its default distance, kept when `persistent` is true.
  private static Content leaf(String persistent) {
    return new Content.Plain(
        "minecraft:oak_leaves",
        Map.of("distance", "7", "persistent", persistent, "waterlogged", "false"));
  }

  // A world that holds the given cells and air in every other cell of the cube.
  private static FloatingComponents.World world(Map<Position, Content> cells) {
    return at -> {
      boolean inside =
          at.x() >= LOW
              && at.x() <= HIGH
              && at.y() >= LOW
              && at.y() <= HIGH
              && at.z() >= LOW
              && at.z() <= HIGH;

      return inside ? Optional.of(cells.getOrDefault(at, AIR)) : Optional.empty();
    };
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  /// A plan being built: the worlds before and after it, and the element that sets each cell it
  /// writes and the one that owns it.
  private static final class Plan {
    final Map<Position, Content> before = new TreeMap<>(Coordinates.BOTTOM_UP);
    final Map<Position, Content> after = new TreeMap<>(Coordinates.BOTTOM_UP);
    final Map<Position, String> owners = new TreeMap<>(Coordinates.BOTTOM_UP);
    final Map<Position, String> setters = new TreeMap<>(Coordinates.BOTTOM_UP);

    // A cell the plan does not write.
    Plan holds(Position at, Content content) {
      before.put(at, content);
      after.put(at, content);

      return this;
    }

    // A cell the element writes and owns.
    Plan writes(Position at, Content content, String element) {
      after.put(at, content);
      setters.put(at, element);
      owners.put(at, element);

      return this;
    }

    // A cell the element writes and does not own, as a clear does.
    Plan clears(Position at, String element) {
      after.put(at, AIR);
      setters.put(at, element);

      return this;
    }

    List<String> falling() {
      return List.copyOf(fallingCells().keySet());
    }

    List<String> decaying() {
      return List.copyOf(decayingCells().keySet());
    }

    // The falling cells by the element they are attributed to.
    Map<String, SortedSet<Position>> fallingCells() {
      return PhysicsRules.falling(
          world(after), REGISTRY, new PhysicsRules.Evaluation(PHYSICS, owners, setters));
    }

    // The decaying leaves by the element they are attributed to.
    Map<String, SortedSet<Position>> decayingCells() {
      return PhysicsRules.decaying(
          world(before), world(after), new PhysicsRules.Evaluation(PHYSICS, owners, setters));
    }
  }

  @Test
  void fallingAtTheLowestCoordinateTreatsTheCellBelowAsUnknown() {
    Position falling = at(LOW, Long.MIN_VALUE, LOW);
    Position opposite = at(LOW, Long.MAX_VALUE, LOW);
    FloatingComponents.World seen =
        cell -> {
          if (cell.equals(opposite)) throw new AssertionError("read wrapped coordinate");
          return Optional.of(cell.equals(falling) ? SAND : AIR);
        };
    var evaluation = new PhysicsRules.Evaluation(PHYSICS, Map.of(), Map.of(falling, "clear"));

    assertEquals(
        Map.of("clear", new TreeSet<>(List.of(falling))),
        PhysicsRules.falling(seen, REGISTRY, evaluation));
  }

  @Test
  void leafAtTheCoordinateLimitDoesNotReachTheOppositeEdge() {
    for (long edge : List.of(Long.MIN_VALUE, Long.MAX_VALUE)) {
      Position leaf = at(edge, LEAF_LEVEL, LOW);
      Position opposite =
          at(edge == Long.MIN_VALUE ? Long.MAX_VALUE : Long.MIN_VALUE, LEAF_LEVEL, LOW);
      FloatingComponents.World seen =
          cell -> {
            if (cell.equals(opposite)) throw new AssertionError("read wrapped coordinate");
            return Optional.of(cell.equals(leaf) ? LEAF : AIR);
          };

      assertEquals(PhysicsRules.LOST, PhysicsRules.distance(seen, PHYSICS, leaf));
    }
  }

  @Test
  void fallingAttributionDoesNotWrapToADistantWrite() {
    Position falling = at(Long.MAX_VALUE, LEAF_LEVEL, LOW);
    Position near = at(Long.MAX_VALUE, NEIGHBORING_LEAF_LEVEL, LOW);
    Position far = at(Long.MIN_VALUE, LEAF_LEVEL, LOW);
    FloatingComponents.World seen = cell -> Optional.of(cell.equals(falling) ? SAND : AIR);
    var evaluation =
        new PhysicsRules.Evaluation(PHYSICS, Map.of(), Map.of(near, "near", far, "far"));

    assertEquals(
        Map.of("near", new TreeSet<>(List.of(falling))),
        PhysicsRules.falling(seen, REGISTRY, evaluation));
  }

  @Test
  void theFallingCellsAreGivenByTheElementEachIsAttributedTo() {
    var plan =
        new Plan()
            .writes(at(9, 5, 8), SAND, "shelf")
            .writes(at(8, 5, 8), SAND, "shelf")
            .writes(at(3, 5, 3), SAND, "ledge")
            .holds(at(3, 4, 3), STONE);

    // The sand over stone stands, so the ledge has none, and the shelf's two cells come in order.
    assertEquals(
        Map.of("shelf", new TreeSet<>(List.of(at(8, 5, 8), at(9, 5, 8)))), plan.fallingCells());
  }

  @Test
  void theDecayingLeavesAreGivenByTheElementEachIsAttributedTo() {
    var plan = row(7).writes(at(7, 5, 8), LEAF, "canopy").writes(at(7, 6, 8), LEAF, "canopy");

    assertEquals(
        Map.of("canopy", new TreeSet<>(List.of(at(7, 5, 8), at(7, 6, 8)))), plan.decayingCells());
  }

  @Test
  void sandWrittenOverAirFalls() {
    assertEquals(List.of("shelf"), new Plan().writes(at(8, 5, 8), SAND, "shelf").falling());
  }

  @Test
  void sandWrittenOnStoneStands() {
    var plan = new Plan().holds(at(8, 4, 8), STONE).writes(at(8, 5, 8), SAND, "shelf");

    assertEquals(List.of(), plan.falling());
  }

  @Test
  void sandOverEachKindOfAirFalls() {
    // The three blocks the kernel knows as air.
    for (String air : List.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air")) {
      var plan =
          new Plan()
              .holds(at(8, 4, 8), new Content.Plain(air, Map.of()))
              .writes(at(8, 5, 8), SAND, "shelf");

      assertEquals(List.of("shelf"), plan.falling(), air);
    }
  }

  @Test
  void sandOverFireOrALiquidFallsThoughTheDumpListsNone() {
    // The game lets a falling block into fire and fluids, and the kernel knows them by
    // block, so a dump without the replaceable trait for them changes nothing.
    for (String free :
        List.of(
            "minecraft:fire",
            "minecraft:soul_fire",
            "minecraft:water",
            "minecraft:lava",
            "minecraft:bubble_column")) {
      var plan =
          new Plan()
              .holds(at(8, 4, 8), new Content.Plain(free, Map.of()))
              .writes(at(8, 5, 8), SAND, "shelf");

      assertEquals(List.of("shelf"), plan.falling(), free);
    }
  }

  @Test
  void sandOverAReplaceableBlockTheDumpGivesFalls() {
    // Short grass is replaceable in the dump.
    var plan = new Plan().holds(at(8, 4, 8), GRASS).writes(at(8, 5, 8), SAND, "shelf");

    assertEquals(List.of("shelf"), plan.falling());
  }

  @Test
  void sandOverABlockTheDumpGivesNoReplaceableTraitStands() {
    // A listed block without the trait, and a block the dump does not list, are not
    // replaceable.
    var listed = new Plan().holds(at(8, 4, 8), DIRT).writes(at(8, 5, 8), SAND, "shelf");
    var unlisted =
        new Plan()
            .holds(at(8, 4, 8), new Content.Plain("other:slab", Map.of()))
            .writes(at(8, 5, 8), SAND, "shelf");

    assertEquals(List.of(), listed.falling());
    assertEquals(List.of(), unlisted.falling());
  }

  @Test
  void sandOverGrassTheSamePlanWritesFalls() {
    // The world after the plan is read, so grass the plan writes counts as it does in
    // the snapshot.
    var plan = new Plan().writes(at(8, 4, 8), GRASS, "meadow").writes(at(8, 5, 8), SAND, "shelf");

    assertEquals(List.of("shelf"), plan.falling());
  }

  @Test
  void sandOverAnUnknownCellFalls() {
    // The cell below the lowest layer is unknown, and the game lets it fall.
    assertEquals(List.of("shelf"), new Plan().writes(at(8, LOW, 8), SAND, "shelf").falling());
  }

  @Test
  void sandLeftOverAClearedCellIsBlamedOnTheClear() {
    // The sand is not written, and the clear below it has no owner.
    var plan =
        new Plan().holds(at(8, 4, 8), STONE).holds(at(8, 5, 8), SAND).clears(at(8, 4, 8), "pit");

    assertEquals(List.of("pit"), plan.falling());
  }

  @Test
  void sandOverAPitTheDesignNeverWroteFalls() {
    // The pit below is air before the plan and the sand is written over it.
    var plan = new Plan().holds(at(8, 3, 8), STONE).writes(at(8, 5, 8), SAND, "cover");

    assertEquals(List.of("cover"), plan.falling());
  }

  @Test
  void unsupportedSandBesideAWriteCellCountsThoughItFloatedBefore() {
    // The game looks at it again when the cell beside it changes.
    var plan = new Plan().holds(at(8, 5, 8), SAND).writes(at(9, 5, 8), STONE, "wall");

    assertEquals(List.of("wall"), plan.falling());
  }

  @Test
  void unsupportedSandTwoStepsFromEveryWriteCellIsNotCounted() {
    // Only a write cell and the cells that share a face with one count.
    var plan = new Plan().holds(at(8, 5, 8), SAND).writes(at(10, 5, 8), STONE, "wall");

    assertEquals(List.of(), plan.falling());
  }

  @Test
  void anElementGetsOneFallingFindingForManyCells() {
    // Exactly one finding to each element.
    var plan = new Plan().writes(at(8, 5, 8), SAND, "shelf").writes(at(12, 5, 8), SAND, "shelf");

    assertEquals(List.of("shelf"), plan.falling());
  }

  @Test
  void aConfirmedFallingCellGoesToItsOwner() {
    // A cell the plan confirms keeps its owner, though another element writes beside.
    var plan = new Plan().holds(at(8, 5, 8), SAND).writes(at(9, 5, 8), STONE, "wall");
    plan.owners.put(at(8, 5, 8), "adopted");

    assertEquals(List.of("adopted"), plan.falling());
  }

  @Test
  void theNearestWriteCellIsTakenByYThenZThenX() {
    // Three write cells one step from the sand, the lowest first.
    var below =
        new Plan()
            .holds(at(8, 5, 8), SAND)
            .holds(at(8, 4, 8), STONE)
            .clears(at(8, 4, 8), "low")
            .writes(at(8, 5, 7), STONE, "north")
            .writes(at(7, 5, 8), STONE, "west");

    assertEquals(List.of("low"), below.falling());

    // With none lower, the smaller z comes before the smaller x.
    var level =
        new Plan()
            .holds(at(8, 5, 8), SAND)
            .writes(at(8, 5, 7), STONE, "north")
            .writes(at(7, 5, 8), STONE, "west");

    assertEquals(List.of("north"), level.falling());

    var west =
        new Plan()
            .holds(at(8, 5, 8), SAND)
            .writes(at(7, 5, 8), STONE, "west")
            .writes(at(9, 5, 8), STONE, "east");

    assertEquals(List.of("west"), west.falling());
  }

  @Test
  void anOwnedWriteCellGoesToItsOwnerOverItsSetter() {
    // The nearest write cell's owner is taken before its setter.
    var plan = new Plan().holds(at(8, 5, 8), SAND).writes(at(9, 5, 8), STONE, "setter");
    plan.owners.put(at(9, 5, 8), "owner");

    assertEquals(List.of("owner"), plan.falling());
  }

  // A row of leaves from x 1 to `last` at y 5, z 8, beside a log at x 0 that the plan holds.
  private static Plan row(long last) {
    var plan = new Plan().holds(at(0, 5, 8), LOG);

    for (long x = 1; x < last; x++) {
      plan.holds(at(x, 5, 8), LEAF);
    }

    return plan;
  }

  @Test
  void aLeafSixStepsFromALogStays() {
    // A path of 6 steps keeps the leaf.
    assertEquals(List.of(), row(6).writes(at(6, 5, 8), LEAF, "canopy").decaying());
  }

  @Test
  void aLeafSevenStepsFromALogDecays() {
    assertEquals(List.of("canopy"), row(7).writes(at(7, 5, 8), LEAF, "canopy").decaying());
  }

  @Test
  void aLeafBesideALogStays() {
    var plan = new Plan().holds(at(8, 5, 8), LOG).writes(at(9, 5, 8), LEAF, "canopy");

    assertEquals(List.of(), plan.decaying());
  }

  @Test
  void aKeptLeafNeverDecays() {
    // The family keeps a leaf whose `persistent` is true.
    assertEquals(List.of(), new Plan().writes(at(8, 5, 8), KEPT, "canopy").decaying());
  }

  @Test
  void aPathRunsOnlyThroughLeaves() {
    // Stone between the leaf and the log is no path.
    var plan =
        new Plan()
            .holds(at(8, 5, 8), LOG)
            .holds(at(9, 5, 8), STONE)
            .writes(at(10, 5, 8), LEAF, "canopy");

    assertEquals(List.of("canopy"), plan.decaying());
  }

  @Test
  void aWrittenLeafCountsThoughItDecayedBefore() {
    // A write cell counts whatever the world before held.
    var plan = new Plan().holds(at(8, 5, 8), LEAF).writes(at(8, 5, 8), LEAF, "canopy");

    assertEquals(List.of("canopy"), plan.decaying());
  }

  @Test
  void anUnwrittenLeafThatDecayedBeforeIsNotCounted() {
    // The leaf would decay without the plan.
    var plan = new Plan().holds(at(8, 5, 8), LEAF).writes(at(9, 5, 8), STONE, "wall");

    assertEquals(List.of(), plan.decaying());
  }

  @Test
  void leavesCutFromTheirLogAreBlamedOnTheCut() {
    // Clearing the log leaves the row with no log; the leaf at x 6 is 6
    // steps from the cleared log, the farthest a counted leaf can be.
    var plan = row(7).clears(at(0, 5, 8), "cut");

    assertEquals(List.of("cut"), plan.decaying());
  }

  @Test
  void aLeafSixStepsFromTheCutIsFoundThroughKeptLeaves() {
    // Only the leaf 6 steps from the cleared log decays; the five kept leaves between
    // never do, so the cut reaches it only by looking 6 steps from the write cell.
    var plan = new Plan().holds(at(0, 5, 8), LOG);

    for (long x = 1; x < 6; x++) {
      plan.holds(at(x, 5, 8), KEPT);
    }

    plan.holds(at(6, 5, 8), LEAF).clears(at(0, 5, 8), "cut");

    assertEquals(List.of("cut"), plan.decaying());
  }

  @Test
  void aLeafOfAFamilyThatKeepsNoStateDecays() {
    // A family whose `kept` is empty keeps no leaf, whatever the leaf's properties.
    var plan = new Plan().writes(at(8, 5, 8), LEAF, "canopy");
    var physics = Map.of("minecraft:oak_leaves", new Physics(Physics.Role.LEAF, Map.of()));

    assertEquals(
        List.of("canopy"),
        List.copyOf(
            PhysicsRules.decaying(
                    world(plan.before),
                    world(plan.after),
                    new PhysicsRules.Evaluation(physics, plan.owners, plan.setters))
                .keySet()));
  }

  @Test
  void anUnwrittenLeafKeptByAnotherPathIsNotCounted() {
    // A second log still reaches the leaf.
    var plan =
        new Plan()
            .holds(at(8, 5, 8), LOG)
            .holds(at(9, 5, 8), LEAF)
            .holds(at(10, 5, 8), LOG)
            .clears(at(8, 5, 8), "cut");

    assertEquals(List.of(), plan.decaying());
  }

  @Test
  void anElementGetsOneDecayingFindingForManyLeaves() {
    // Exactly one finding to each element.
    var plan = new Plan().writes(at(8, 5, 8), LEAF, "canopy").writes(at(20, 5, 8), LEAF, "canopy");

    assertEquals(List.of("canopy"), plan.decaying());
  }
}
