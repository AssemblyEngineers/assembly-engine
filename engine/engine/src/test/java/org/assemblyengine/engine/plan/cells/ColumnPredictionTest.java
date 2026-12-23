package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.FENCE;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.side;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Holds the prediction of a column of blocks that read the one above to a cost that follows its
/// cells and to a depth that does not follow its height.
class ColumnPredictionTest {
  private static final String WALL = "minecraft:cobblestone_wall";

  private static final List<Registry.Direction> SIDES =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);

  private static final Content A_WALL = new Content.Plain(WALL, Map.of());

  private static Registry.Family sided(List<String> values, boolean post) {
    var properties = new LinkedHashMap<String, List<String>>();
    var defaults = new LinkedHashMap<String, String>();
    for (Registry.Direction side : SIDES) {
      properties.put(side(side), values);
      defaults.put(side(side), values.get(0));
    }
    if (post) {
      properties.put("up", List.of("true", "false"));
      defaults.put("up", "true");
    }
    return RegistryFixtures.family(new Registry.States(properties, defaults));
  }

  private static Registry registry() {
    var blocks = new LinkedHashMap<>(sturdy().blocks());
    blocks.put(WALL, sided(List.of("none", "low", "tall"), true));
    blocks.put(FENCE, sided(List.of("false", "true"), false));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static SortedMap<String, Connection> rules(
      String block, String connected, String unconnected, @Nullable String covered) {
    var rules = new TreeMap<String, Connection>();
    for (Registry.Direction side : SIDES) {
      rules.put(
          side(side),
          new Connection(
              side,
              connected,
              unconnected,
              List.of(any(block), new Connection.Neighbor.Sturdy(CellPrediction.opposite(side))),
              Optional.ofNullable(covered)));
    }
    return rules;
  }

  private static FamilyDeclarations families() {
    var sides = SIDES.stream().map(CellPlannerFixtures::side).sorted().toList();
    var mask = new Mask(sides, List.of(), List.of());
    return new FamilyDeclarations(
        Map.of(),
        Map.of(
            WALL, rules(WALL, "low", "none", "tall"),
            FENCE, rules(FENCE, "true", "false", null)),
        Map.of(),
        Map.of(WALL, new Post("up", "true", "false")),
        Set.of(FENCE),
        Map.of(),
        Map.of(WALL, mask, FENCE, mask),
        Map.of());
  }

  @Test
  void aColumnAsTallAsAGridMayBeTakesNoDeeperAStack() throws Exception {
    int tall = 100_000;
    var section = new TreeMap<Position, BlockState>();
    for (int y = 0; y < tall; y++) {
      section.put(new Position(0, y, 0), new BlockState(WALL, Map.of()));
    }

    var task = new FutureTask<>(() -> EndlessPath.planned(registry(), families(), section));
    // Far less than a call for each row would need.
    var thread = new Thread(null, task, "small-stack", 256 * 1024);
    thread.start();
    Map<Position, BlockState> planned = get(task);

    assertEquals(tall, planned.size());
    assertEquals("tall", planned.get(new Position(0, 0, 0)).properties().get("east"));
    assertEquals("low", planned.get(new Position(0, tall - 1, 0)).properties().get("east"));
    assertEquals("false", planned.get(new Position(0, 0, 0)).properties().get("up"));
  }

  private static <T> T get(FutureTask<T> task) throws InterruptedException {
    try {
      return task.get();
    } catch (ExecutionException failed) {
      throw new AssertionError(failed.getCause());
    }
  }

  @Test
  void theLookupsOfAGridOfWallsGrowWithItsCellsInEitherOrder() {
    int size = 100;
    var cells = new ArrayList<Position>();
    for (int y = 0; y < size; y++) {
      for (int z = 0; z < size; z++) {
        cells.add(new Position(0, y, z));
      }
    }
    var set = Set.copyOf(cells);

    for (int order = 0; order < 2; order++) {
      var lookups = new AtomicLong();
      var prediction =
          new CellPrediction(
              registry(),
              families(),
              WorldFaults.view(holding(Map.of())),
              at -> {
                lookups.incrementAndGet();
                return Optional.of(set.contains(new Position(0, at.y(), at.z())) ? A_WALL : AIR);
              });
      cells.forEach(at -> prediction.planned(at, A_WALL));

      // A prediction looks up a handful of cells. One for each cell under each cell would be
      // hundreds.
      assertTrue(
          lookups.get() < 25L * cells.size(), lookups + " lookups for " + cells.size() + " cells");
      Collections.reverse(cells);
    }
  }

  @Test
  void whatACellIsPlannedToHoldDoesNotDependOnWhatWasAskedBefore() {
    var random = new Random(280);
    Registry registry = registry();
    List<Content> blocks = List.of(A_WALL, A_WALL, A_WALL, content(FENCE, registry, random), STONE);
    for (int run = 0; run < 300; run++) {
      var setting = new TreeMap<Position, Content>();
      var held = new TreeMap<Position, Content>();
      for (int x = 4; x < 7; x++) {
        for (int z = 4; z < 6; z++) {
          for (int y = 1; y < 9; y++) {
            var at = new Position(x, y, z);
            if (random.nextInt(10) < 7) {
              setting.put(at, blocks.get(random.nextInt(blocks.size())));
            }
            // Most of what is there is the block to be set, so that many cells are in place.
            if (random.nextInt(10) < 6) {
              Content there = setting.getOrDefault(at, STONE);
              if (random.nextInt(5) == 0) {
                there = blocks.get(random.nextInt(blocks.size()));
              }
              held.put(at, content(there.block(), registry, random));
            }
          }
        }
      }

      var view = WorldFaults.view(holding(held));
      Function<Position, Optional<Content>> lookup = at -> Optional.ofNullable(setting.get(at));
      var shared = new CellPrediction(registry, families(), view, lookup);
      var asked = new ArrayList<>(setting.keySet());
      Collections.shuffle(asked, random);
      for (Position at : asked) {
        // Now and then another element's content, as a cell that elements share is asked with.
        Content set = random.nextInt(8) == 0 ? STONE : setting.get(at);
        var alone = new CellPrediction(registry, families(), view, lookup);
        String where = "run " + run + " at " + at;

        assertEquals(alone.planned(at, set), shared.planned(at, set), where);
        assertEquals(
            alone.postCheck(at, set, setting.keySet()),
            shared.postCheck(at, set, setting.keySet()),
            where);
      }
    }
  }

  /// A state of the block drawn from those the registry gives it.
  private static Content content(String block, Registry registry, Random random) {
    var properties = new TreeMap<String, String>();
    Registry.Family listed = registry.blocks().get(block);
    if (listed != null) {
      new TreeSet<>(listed.states().properties().keySet())
          .forEach(name -> {
            List<String> values = listed.states().properties().get(name);
            properties.put(name, values.get(random.nextInt(values.size())));
          });
    }
    return new Content.Plain(block, properties);
  }
}
