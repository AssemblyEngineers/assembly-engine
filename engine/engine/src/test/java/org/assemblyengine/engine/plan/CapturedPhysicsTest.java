package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.Test;

/// Exercises simultaneous removal against independent physical scenarios.
class CapturedPhysicsTest {
  private static final long WEST_COLUMN = 0;
  private static final long EAST_COLUMN = 1;
  private static final long LOG_COLUMN = 5;
  private static final long LEAF_COLUMN = 6;
  private static final long FALLING_COLUMN = 10;
  private static final long REMOVAL_COLUMN = 11;
  private static final long UNKNOWN_FAR_COLUMN = 50;
  private static final long UNKNOWN_NEAR_COLUMN = 40;
  private static final long FLOOR_LAYER = 0;
  private static final long LOWER_LAYER = 1;
  private static final long MIDDLE_LAYER = 2;
  private static final long UPPER_LAYER = 3;
  private static final long WORLD_Z_ORIGIN = 0;
  private static final long WORLD_FLOOR = 0;
  private static final Position WORLD_ORIGIN = at(WEST_COLUMN, FLOOR_LAYER, WORLD_Z_ORIGIN);
  private static final Position WEST_LOWER_CELL = at(WEST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
  private static final Position WEST_MIDDLE_CELL = at(WEST_COLUMN, MIDDLE_LAYER, WORLD_Z_ORIGIN);
  private static final Position EAST_MIDDLE_CELL = at(EAST_COLUMN, MIDDLE_LAYER, WORLD_Z_ORIGIN);
  private static final Position WEST_UPPER_CELL = at(WEST_COLUMN, UPPER_LAYER, WORLD_Z_ORIGIN);
  private static final Position LOG_SUPPORT = at(LOG_COLUMN, FLOOR_LAYER, WORLD_Z_ORIGIN);
  private static final Position LOG_CELL = at(LOG_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
  private static final Position LEAF_SUPPORT = at(LEAF_COLUMN, FLOOR_LAYER, WORLD_Z_ORIGIN);
  private static final Position LEAF_CELL = at(LEAF_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
  private static final Position FAR_UNKNOWN_REMOVAL =
      at(UNKNOWN_FAR_COLUMN, MIDDLE_LAYER, WORLD_Z_ORIGIN);
  private static final Position NEAR_UNKNOWN_REMOVAL =
      at(UNKNOWN_NEAR_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
  private static final Position LOWER_FALLING_CELL =
      at(FALLING_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
  private static final Position UPPER_FALLING_CELL =
      at(FALLING_COLUMN, MIDDLE_LAYER, WORLD_Z_ORIGIN);
  private static final Position UNRELATED_REMOVAL = at(REMOVAL_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
  private static final Content AIR = block("air");
  private static final Content STONE = block("stone");
  private static final Content SAND = block("sand");
  private static final Content LOG = block("oak_log");
  private static final Content LEAF =
      new Content.Plain("minecraft:oak_leaves", Map.of("persistent", "false"));
  private static final Map<String, Physics> PHYSICS =
      Map.of(
          "minecraft:sand", new Physics(Physics.Role.FALLS, Map.of()),
          "minecraft:oak_log", new Physics(Physics.Role.LOG, Map.of()),
          "minecraft:oak_leaves", new Physics(Physics.Role.LEAF, Map.of("persistent", "true")));

  @Test
  void removalUnionsFloatingFallingAndDecayingWithoutAChainReaction() throws Exception {
    var cells = new HashMap<Position, Content>();
    cells.put(WORLD_ORIGIN, STONE);
    cells.put(WEST_LOWER_CELL, STONE);
    cells.put(WEST_MIDDLE_CELL, SAND);
    cells.put(EAST_MIDDLE_CELL, STONE);
    cells.put(WEST_UPPER_CELL, SAND);
    cells.put(LOG_SUPPORT, STONE);
    cells.put(LOG_CELL, LOG);
    cells.put(LEAF_SUPPORT, STONE);
    cells.put(LEAF_CELL, LEAF);
    var removed = List.of(LOG_CELL, WEST_LOWER_CELL, WEST_LOWER_CELL);
    var result = CapturedPhysics.stranded(world(cells), WORLD_FLOOR, registry(), PHYSICS, removed);
    assertEquals(List.of(LEAF_CELL, WEST_MIDDLE_CELL, EAST_MIDDLE_CELL, WEST_UPPER_CELL), result);
  }

  @Test
  void unknownRemovalIsReportedInPositionOrder() throws Exception {
    var failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                CapturedPhysics.stranded(
                    world(Map.of()),
                    WORLD_FLOOR,
                    registry(),
                    PHYSICS,
                    List.of(FAR_UNKNOWN_REMOVAL, NEAR_UNKNOWN_REMOVAL)));
    assertEquals("Unknown cell at 40,1,0", failure.getMessage());
  }

  @Test
  void anAlreadyFloatingFallingCellIsCountedWithoutSimulatingItsFall() throws Exception {
    var cells = Map.of(LOWER_FALLING_CELL, SAND, UPPER_FALLING_CELL, SAND);
    assertEquals(
        List.of(LOWER_FALLING_CELL),
        CapturedPhysics.stranded(
            world(cells), WORLD_FLOOR, registry(), PHYSICS, List.of(UNRELATED_REMOVAL)));
  }

  private static Content block(String name) {
    return new Content.Plain("minecraft:" + name, Map.of());
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  private static FloatingComponents.World world(Map<Position, Content> cells) {
    return at ->
        at.x() < -16 || at.x() > 31 || at.y() < 0 || at.y() > 31 || at.z() < -16 || at.z() > 15
            ? Optional.empty()
            : Optional.of(cells.getOrDefault(at, AIR));
  }

  private static Registry registry() throws Exception {
    byte[] bytes =
        Files.readAllBytes(
            Path.of(
                System.getProperty("assembly.fixtureRoot"),
                "lowering",
                "base",
                "site",
                ".ae",
                "registry",
                "9e134178abf5e090afd0c2c90c098a7ca2ed5307df56df6b69ba9364ffee5e15.json"));
    return ((Parsed.Accepted<Registry>) Registry.read(bytes)).value();
  }
}
