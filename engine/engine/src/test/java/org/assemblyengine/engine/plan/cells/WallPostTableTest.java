package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Holds the plan to the table of `neighbor-states/wall-posts`, which the sync mod holds the game
/// to, with the families of the checked-in vanilla pack and the registry dump it is checked
/// against.
class WallPostTableTest {
  private static final Path PACK = Path.of("..", "packs", "vanilla-1.20.1");
  private static final Path TABLE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "neighbor-states/wall-posts/table.txt");
  private static final String WALL = "minecraft:cobblestone_wall";
  private static final List<String> CAPS =
      List.of(
          "minecraft:oak_fence",
          "minecraft:nether_brick_fence",
          "minecraft:glass_pane",
          "minecraft:iron_bars");
  // The order of the four letters of a set of sides.
  private static final List<Registry.Direction> SIDES =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);
  private static final Position BELOW = new Position(2, 1, 2);
  private static final Position ABOVE = new Position(2, 2, 2);

  @TempDir static Path site;

  private static Registry registry;
  private static Map<String, Family> families;

  @BeforeAll
  static void loadTheVanillaPack() throws IOException {
    Parsed<Registry> parsed =
        Registry.read(Files.readAllBytes(PACK.resolve("registry-1.20.1.json")));
    registry = (Registry) assertInstanceOf(Parsed.Accepted.class, parsed).value();

    byte[] jar = Files.readAllBytes(PACK.resolve("vanilla-1.20.1.jar"));
    Fingerprint fingerprint = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae").resolve("components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"vanilla_1_20_1\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");

    var outcome = ComponentRegistry.load(site);
    Loaded loaded = (Loaded) assertInstanceOf(Outcome.Done.class, outcome).value();
    families =
        loaded.families().stream()
            .collect(
                Collectors.toMap(Family::block, Function.identity(), (a, _) -> a, TreeMap::new));
  }

  @Test
  void everyFenceAndPaneGivesTheWallUnderItTheSidesAndPostOfTheTable() throws IOException {
    List<String> lines = Files.readAllLines(TABLE, StandardCharsets.UTF_8);
    List<String> header = List.of(lines.getFirst().split(" ", -1));
    assertEquals(17, lines.size(), "a row for each set of connected sides");

    for (String line : lines.subList(1, lines.size())) {
      List<String> row = List.of(line.split(" ", -1));
      assertEquals(header.size(), row.size(), line);

      for (int column = 1; column < header.size(); column++) {
        for (String cap : CAPS) {
          assertPlanned(cap, row.getFirst(), header.get(column), row.get(column));
        }
      }
    }
  }

  // Plans a wall with a cap on it, both set, with stone beside each on the sides its set names, so
  // that the wall connects on `connects` and the cap holds `arms`.
  private static void assertPlanned(String cap, String connects, String arms, String post) {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    for (int i = 0; i < SIDES.size(); i++) {
      if (connects.charAt(i) != '-') {
        held.put(beside(BELOW, SIDES.get(i)), STONE);
      }
      if (arms.charAt(i) != '-') {
        held.put(beside(ABOVE, SIDES.get(i)), STONE);
      }
    }

    CellPlanner.Planned planned =
        predicted(
            registry,
            families,
            holding(held),
            List.of(),
            element("wall", WALL, BELOW, BELOW),
            element("cap", cap, ABOVE, ABOVE));

    String at = cap + " over " + connects + " with arms " + arms;
    assertEquals(
        List.of(),
        described(planned).stream().filter(found -> found.startsWith("AE5270 ")).toList(),
        at);

    var to = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    for (var cell : planned.cells()) {
      to.put(cell.at(), cell.to());
    }

    Map<String, String> wall = to.get(BELOW).properties();
    Map<String, String> above = to.get(ABOVE).properties();
    for (int i = 0; i < SIDES.size(); i++) {
      String name = CellPlannerFixtures.side(SIDES.get(i));
      boolean connected = connects.charAt(i) != '-';
      boolean armed = arms.charAt(i) != '-';

      assertEquals(Boolean.toString(armed), above.get(name), at + ", the cap's " + name);
      assertEquals(
          connected ? armed ? "tall" : "low" : "none", wall.get(name), at + ", the " + name);
    }
    assertEquals(post.equals("R") ? "true" : "false", wall.get("up"), at + ", the post");
  }

  private static Position beside(Position at, Registry.Direction side) {
    return CellPrediction.step(at, side);
  }
}
