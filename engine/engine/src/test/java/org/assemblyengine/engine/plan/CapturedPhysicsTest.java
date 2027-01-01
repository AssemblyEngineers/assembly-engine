package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.engine.plan.CapturedPhysics.PhysicalInputs;
import org.assemblyengine.engine.solve.CapturedSolverInputs.Cell;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;
import org.assemblyengine.engine.solve.CapturedWorld.State;
import org.assemblyengine.engine.solve.StrandedQueries;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.Test;

/// Exercises simultaneous edits against independent physical scenarios.
class CapturedPhysicsTest {
  private static final int REPLAY_BUDGET = 6;
  private static final int ONE_ANSWER_BUDGET = 3;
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
  void aReviewSharesOnlyTheSameWorldRegistryAndPhysics() throws Exception {
    var snapshot = PlanData.airChunk();
    var registry = PlanData.registry();
    var inputs = new PhysicalInputs(snapshot, registry, PHYSICS);
    var changedWorld =
        new PhysicalInputs(
            PlanData.snapshot(1, 0, 1, 1, List.of(PlanData.air(1, 0, 16))), registry, PHYSICS);
    var changedRegistry = new PhysicalInputs(snapshot, PlanData.supported(), PHYSICS);
    var changedRules = new PhysicalInputs(snapshot, registry, Map.of());
    var cell = new Cell(WEST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
    var clears = List.of(cell);
    var current = replay(clears, List.of(cell));
    var stale = replay(clears, List.of());
    var reads = new AtomicInteger();
    PhysicalCheck operation =
        (removed, states) -> {
          reads.incrementAndGet();
          return List.of(cell);
        };
    CapturedPhysics.sharingReplay(() -> {
      assertTrue(current.test(CapturedPhysics.planningCheck(inputs, operation)));
      assertFalse(stale.test(CapturedPhysics.planningCheck(inputs, operation)));
      assertEquals(1, reads.get());
      for (var changed : List.of(changedWorld, changedRegistry, changedRules)) {
        assertTrue(current.test(CapturedPhysics.planningCheck(changed, operation)));
      }
      assertEquals(4, reads.get());
      var checked = CapturedPhysics.planningCheck(inputs, operation);
      checked.stranded(clears, Map.of());
      checked.stranded(List.of(), Map.of(cell, new State(STONE.block(), Map.of())));
      checked.stranded(List.of(), Map.of());
      assertEquals(7, reads.get());
      return null;
    });
    assertTrue(current.test(CapturedPhysics.planningCheck(inputs, operation)));
    assertEquals(8, reads.get());
  }

  @Test
  void aRefusedQueryAndAnInterruptedReviewLeaveNoReusableAnswer() {
    var inputs = new PhysicalInputs(PlanData.airChunk(), PlanData.registry(), PHYSICS);
    var reads = new AtomicInteger();
    PhysicalCheck operation =
        (removed, states) -> {
          if (reads.getAndIncrement() == 0) throw new IllegalStateException("No stored snapshot");
          return List.of();
        };
    assertThrows(
        CancellationException.class,
        () ->
            CapturedPhysics.sharingReplay(() -> {
              assertThrows(
                  IllegalStateException.class,
                  () ->
                      CapturedPhysics.planningCheck(inputs, operation)
                          .stranded(List.of(), Map.of()));
              CapturedPhysics.planningCheck(inputs, operation).stranded(List.of(), Map.of());
              throw new CancellationException();
            }));
    CapturedPhysics.sharingReplay(() -> {
      CapturedPhysics.planningCheck(inputs, operation).stranded(List.of(), Map.of());
      return null;
    });
    assertEquals(3, reads.get());
  }

  @Test
  void savedMembersShareThePhysicalAnswerButCompareTheirOwnExpectations() throws Exception {
    var cell = new Cell(WEST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
    var cleared = List.of(cell);
    var reads = new AtomicInteger();
    PhysicalCheck check =
        (removed, states) -> {
          reads.incrementAndGet();
          return List.of(cell);
        };
    var current = replay(cleared, List.of(cell));
    var stale = replay(cleared, List.of());
    var shared = CapturedPhysics.sharedReplay(check, REPLAY_BUDGET);
    assertTrue(current.test(shared));
    assertFalse(stale.test(shared));
    assertEquals(1, reads.get());
    assertTrue(current.test(CapturedPhysics.sharedReplay(check, REPLAY_BUDGET)));
    assertEquals(2, reads.get());
  }

  private static Predicate<PhysicalCheck> replay(List<Cell> clears, List<Cell> result)
      throws Exception {
    var queries = new StrandedQueries();
    queries.observe((removed, states) -> result, clears, Map.of());
    var input = CanonicalJson.stream(CanonicalJson.write(queries.observation().orElseThrow()));
    assertEquals(Token.START_ARRAY, input.next());
    return StrandedQueries.read(input);
  }

  @Test
  void theSharedBudgetEvictsOldAnswersAndSkipsOversizedResults() {
    var cell = new Cell(WEST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
    var other = new Cell(EAST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
    var reads = new AtomicInteger();
    var shared =
        CapturedPhysics.sharedReplay(
            (removed, states) -> {
              reads.incrementAndGet();
              return List.of(cell);
            },
            ONE_ANSWER_BUDGET);
    shared.stranded(List.of(cell), Map.of());
    shared.stranded(List.of(other), Map.of());
    shared.stranded(List.of(cell), Map.of());
    assertEquals(3, reads.get());
    var oversized = List.of(cell, other);
    assertEquals(List.of(cell), shared.stranded(oversized, Map.of()));
    assertEquals(List.of(cell), shared.stranded(oversized, Map.of()));
    shared.stranded(List.of(cell), Map.of());
    assertEquals(5, reads.get());
  }

  @Test
  void replacementsAndTheirPropertiesDistinguishEdits() {
    var cell = new Cell(WEST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
    var reads = new AtomicInteger();
    var shared =
        CapturedPhysics.sharedReplay(
            (removed, states) -> {
              reads.incrementAndGet();
              return List.of();
            },
            REPLAY_BUDGET);
    var log = new State(LOG.block(), Map.of("axis", "x"));
    var upright = new State(LOG.block(), Map.of("axis", "y"));
    shared.stranded(List.of(), Map.of(cell, log));
    shared.stranded(List.of(), Map.of(cell, upright));
    shared.stranded(List.of(cell), Map.of());
    shared.stranded(List.of(), Map.of(cell, log));
    assertEquals(3, reads.get());
  }

  @Test
  void anEditKeepsItsOwnCopyOfTheReplacements() {
    var cell = new Cell(WEST_COLUMN, LOWER_LAYER, WORLD_Z_ORIGIN);
    var log = new State(LOG.block(), Map.of("axis", "x"));
    var checked = new ArrayList<Map<Cell, State>>();
    PhysicalCheck check =
        (removed, states) -> {
          checked.add(states);
          return List.of();
        };
    var shared = CapturedPhysics.sharedReplay(check, REPLAY_BUDGET);
    var queries = new StrandedQueries();

    var edit = new HashMap<>(Map.of(cell, log));
    shared.stranded(List.of(), edit);
    queries.observe(check, List.of(), edit);
    edit.clear();
    assertEquals(List.of(Map.of(cell, log), Map.of(cell, log)), checked);
    checked.forEach(
        states -> assertThrows(UnsupportedOperationException.class, () -> states.remove(cell)));
  }

  @Test
  void aCancelledOrRefusedCheckLeavesNoAnswer() {
    var reads = new AtomicInteger();
    var shared =
        CapturedPhysics.sharedReplay(
            (removed, states) -> {
              if (reads.getAndIncrement() == 0) throw new CancellationException();
              if (reads.get() == 2) throw new IllegalStateException("No stored snapshot");
              return List.of();
            },
            REPLAY_BUDGET);
    assertThrows(CancellationException.class, () -> shared.stranded(List.of(), Map.of()));
    assertThrows(IllegalStateException.class, () -> shared.stranded(List.of(), Map.of()));
    assertEquals(List.of(), shared.stranded(List.of(), Map.of()));
    assertEquals(3, reads.get());
  }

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

  @Test
  void simultaneousTrunkReplacementsPreserveBothCrowns() throws Exception {
    var eastRoot = at(9, FLOOR_LAYER, WORLD_Z_ORIGIN);
    var eastTrunk = at(9, LOWER_LAYER, WORLD_Z_ORIGIN);
    var eastCrown = LOWER_FALLING_CELL;
    var eastCrownGround = at(FALLING_COLUMN, FLOOR_LAYER, WORLD_Z_ORIGIN);
    var captured =
        world(
            Map.of(
                LOG_SUPPORT,
                STONE,
                LOG_CELL,
                LOG,
                LEAF_SUPPORT,
                STONE,
                LEAF_CELL,
                LEAF,
                eastRoot,
                STONE,
                eastTrunk,
                LOG,
                eastCrownGround,
                STONE,
                eastCrown,
                LEAF));
    var oak = registry();
    var blocks = new HashMap<>(oak.blocks());
    blocks.put("minecraft:birch_log", blocks.get("minecraft:oak_log"));
    var registry = new Registry(oak.game(), oak.mods(), blocks);
    var physics = new HashMap<>(PHYSICS);
    physics.put("minecraft:birch_log", PHYSICS.get("minecraft:oak_log"));
    var birch = new State("minecraft:birch_log", Map.of("axis", "y"));
    var removed = List.of(eastTrunk, LOG_CELL, eastTrunk);
    var replacements = new LinkedHashMap<Position, State>();
    replacements.put(eastTrunk, birch);
    replacements.put(LOG_CELL, birch);
    assertEquals(
        List.of(),
        CapturedPhysics.stranded(captured, WORLD_FLOOR, registry, physics, removed, replacements));

    replacements.put(eastTrunk, new State("minecraft:stone", Map.of()));
    assertEquals(
        List.of(eastCrown),
        CapturedPhysics.stranded(captured, WORLD_FLOOR, registry, physics, removed, replacements));
    assertEquals(
        List.of(LEAF_CELL, eastCrown),
        CapturedPhysics.stranded(captured, WORLD_FLOOR, registry, physics, removed));
  }

  @Test
  void aReplacementInTheClearListCanItselfBeUnsupported() throws Exception {
    var replacement = new State("minecraft:stone", Map.of());
    assertEquals(
        List.of(WEST_MIDDLE_CELL),
        CapturedPhysics.stranded(
            world(Map.of()),
            WORLD_FLOOR,
            registry(),
            PHYSICS,
            List.of(WEST_MIDDLE_CELL),
            Map.of(WEST_MIDDLE_CELL, replacement)));
  }

  @Test
  void replacementStatesAndPositionsMustBeKnown() throws Exception {
    var registry = registry();
    for (State malformed :
        List.of(
            new State("fixture:unregistered", Map.of()),
            new State("invalid block", Map.of()),
            new State("minecraft:oak_log", Map.of()),
            new State("minecraft:oak_log", Map.of("axis", "invalid")),
            new State("minecraft:oak_log", Map.of("axis", "y", "extra", "true")))) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              CapturedPhysics.stranded(
                  world(Map.of()),
                  WORLD_FLOOR,
                  registry,
                  PHYSICS,
                  List.of(),
                  Map.of(WEST_LOWER_CELL, malformed)));
    }
    var stone = new State("minecraft:stone", Map.of());
    var error =
        assertThrows(
            IllegalStateException.class,
            () ->
                CapturedPhysics.stranded(
                    world(Map.of()),
                    WORLD_FLOOR,
                    registry,
                    PHYSICS,
                    List.of(FAR_UNKNOWN_REMOVAL),
                    Map.of(NEAR_UNKNOWN_REMOVAL, stone)));
    assertEquals("Unknown cell at 40,1,0", error.getMessage());
  }

  @Test
  void theKitsOfOneSolveShareOneParseOfTheRegistry() throws Exception {
    var registry = registry();
    var parses = new AtomicInteger();
    var kits =
        CapturedPhysics.kits(() -> {
          parses.incrementAndGet();
          return registry;
        });
    assertEquals(0, parses.get(), "no kit was read");

    byte[] sound =
        "kit plain { version = 1 roles = {} legend = {} }\n".getBytes(StandardCharsets.UTF_8);
    byte[] broken = "kit plain {}\n".getBytes(StandardCharsets.UTF_8);
    assertTrue(kits.kit("data/a.aekit", sound, _ -> {}).isPresent());
    assertTrue(kits.kit("data/b.aekit", broken, _ -> {}).isEmpty());
    assertTrue(kits.kit("data/c.aekit", sound, _ -> {}).isPresent());

    assertEquals(1, parses.get());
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
