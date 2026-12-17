package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.side;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.Test;

/// A disputed write above a wall leaves its post prediction dependent on the snapshot.
class WallPostConflictTest {
  private static final String WALL = "minecraft:cobblestone_wall";
  private static final Position LOWER = new Position(2, 1, 2);
  private static final Position UPPER = new Position(2, 2, 2);
  private static final List<Registry.Direction> HORIZONTAL =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);

  @Test
  void completeSharedArmsKeepThePostDownEvenWithAnExtraArmAbove() {
    assertPostUnderConflict(wall(false, "low", "low", "none", "low"), false);
  }

  @Test
  void anOppositePairAcrossTheLineDoesNotCompleteTheOneSharedArm() {
    assertPostUnderConflict(wall(false, "low", "none", "low", "low"), true);
  }

  private static void assertPostUnderConflict(Content upper, boolean raised) {
    var snapshot =
        holding(
            Map.of(
                UPPER,
                upper,
                new Position(2, 1, 1),
                STONE,
                new Position(2, 1, 3),
                STONE,
                new Position(2, 0, 2),
                STONE));
    var lower = element("lower", WALL, LOWER, LOWER);
    var first = element("first", "minecraft:stone", UPPER, UPPER);
    var second = element("second", "minecraft:stone", UPPER, UPPER);
    var plan =
        predicted(
            registry(), Map.of(WALL, wallFamily()), snapshot, List.of(), lower, first, second);

    // The conflict leaves the upper wall in place, so its arms decide the lower post.
    assertEquals(List.of(new ConflictCell(UPPER, List.of("first", "second"))), plan.conflicts());
    assertEquals(
        List.of(write(LOWER, AIR, wall(raised, "low", "low", "none", "none"), "lower")),
        plan.cells());
  }

  private static Content wall(
      boolean raised, String north, String south, String west, String east) {
    return new Content.Plain(
        WALL,
        Map.of(
            "up",
            Boolean.toString(raised),
            "north",
            north,
            "south",
            south,
            "west",
            west,
            "east",
            east));
  }

  private static Registry registry() {
    var values = new TreeMap<String, List<String>>();
    HORIZONTAL.forEach(direction -> values.put(side(direction), List.of("none", "low")));
    values.put("up", List.of("true", "false"));
    var defaults = wall(true, "none", "none", "none", "none").properties();
    var blocks = new LinkedHashMap<>(sturdy().blocks());
    blocks.put(WALL, RegistryFixtures.family(new Registry.States(values, defaults)));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static Family wallFamily() {
    var rules = new TreeMap<String, Connection>();
    for (Registry.Direction direction : HORIZONTAL) {
      rules.put(
          side(direction),
          new Connection(direction, "low", "none", List.of(any("minecraft:stone"))));
    }
    var mask = new Mask(List.copyOf(rules.keySet()), List.of(), List.of());
    return family(
        WALL,
        new Family.Writes(Optional.empty(), mask, List.of(), List.of()),
        new Family.Behavior(
            rules, Optional.empty(), Optional.of(new Post("up", "true", "false")), false));
  }
}
