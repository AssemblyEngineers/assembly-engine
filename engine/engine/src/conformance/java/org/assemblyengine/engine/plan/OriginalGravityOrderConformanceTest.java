package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every captured-gravity case through the engine's unit ordering.
class OriginalGravityOrderConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "original-gravity-order");
  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1", "source.txt");
  private static final String EACH_FALLING = "@falling";

  /// A synthetic hold from one unit to another.
  private record Hold(String first, String then) {}

  /// Captured contents and written unit inputs for one case.
  private record Input(
      long top,
      Map<Position, Content> captured,
      Map<Position, String> names,
      List<WriteCell> writes,
      Registry registry) {}

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (var entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "the original gravity fixtures hold no case");
    Set<String> falling =
        Files.readAllLines(VANILLA, StandardCharsets.UTF_8).stream()
            .filter(line -> line.startsWith("falls "))
            .map(line -> line.substring("falls ".length()))
            .collect(Collectors.toSet());

    assertFalse(falling.isEmpty(), "the vanilla pack lists no falling block");
    var tests = new ArrayList<DynamicTest>();
    for (Path path : cases) {
      String name = path.getFileName().toString();
      List<String> rows = Files.readAllLines(path.resolve("input.txt"), StandardCharsets.UTF_8);
      if (rows.stream().anyMatch(row -> row.contains(EACH_FALLING))) {
        for (String block : falling.stream().sorted().toList()) {
          List<String> concrete =
              rows.stream().map(row -> row.replace(EACH_FALLING, block)).toList();
          tests.add(dynamicTest(name + " " + block, () -> run(path, concrete, falling)));
        }
      } else {
        tests.add(dynamicTest(name, () -> run(path, rows, falling)));
      }
    }
    return tests.stream();
  }

  private static void run(Path path, List<String> rows, Set<String> falling) throws IOException {
    Input input = input(rows);
    var capture =
        new WriteOrder.Capture(
            input.top(), at -> Optional.of(input.captured().getOrDefault(at, WriteCell.AIR)));
    WriteOrder.Result result = WriteOrder.of(input.writes(), input.registry(), falling, capture);
    Path refused = path.resolve("findings.txt");

    if (Files.exists(refused)) {
      var finding = assertInstanceOf(WriteOrder.Result.Refused.class, result);
      String source = input.names().get(finding.support().at());
      String actual =
          Code.ORIGINAL_GRAVITY_ORDER.text() + " " + finding.cause().text() + " " + source;
      assertEquals(Files.readString(refused, StandardCharsets.UTF_8).strip(), actual);
      return;
    }

    var ordered = assertInstanceOf(WriteOrder.Result.Ordered.class, result);
    List<String> order = ordered.units().stream().map(unit -> name(unit, input.names())).toList();
    assertEquals(
        Files.readString(path.resolve("order.txt"), StandardCharsets.UTF_8).strip(),
        String.join(" ", order));

    Path expectedStages = path.resolve("stages.txt");
    if (Files.exists(expectedStages)) {
      List<String> expected = Files.readAllLines(expectedStages, StandardCharsets.UTF_8);
      int largest = Integer.parseInt(expected.getFirst());
      assertEquals(expected.getLast(), stages(largest, ordered.units(), order));
    }
  }

  private static String stages(int largest, List<List<WriteCell>> units, List<String> names) {
    var done = assertInstanceOf(Outcome.Done.class, Staging.split(largest, units));
    var split = assertInstanceOf(Staging.class, done.value());
    var stages = new ArrayList<String>();
    int start = 0;
    for (int size : split.stages()) {
      int end = start + size;
      stages.add(String.join(" ", names.subList(start, end)));
      start = end;
    }
    assertEquals(names.size(), start);
    return String.join(";", stages);
  }

  private static String name(List<WriteCell> unit, Map<Position, String> names) {
    String expected = names.get(unit.getFirst().at());
    for (WriteCell cell : unit) assertEquals(expected, names.get(cell.at()), "unit membership");
    return expected;
  }

  private static Input input(List<String> lines) {
    long top = Long.parseLong(lines.getFirst().split(" ", -1)[1]);
    Map<Position, Content> captured = new HashMap<>();
    Map<Position, String> names = new HashMap<>();
    var sorted = new TreeMap<Position, WriteCell>();
    var holds = new ArrayList<Hold>();
    var replaceable = new HashSet<String>();

    for (String line : lines.subList(1, lines.size())) {
      String[] fields = line.split(" ", -1);
      switch (fields[0]) {
        case "cell" -> {
          Position at = position(fields[1]);
          Content found = content(fields[2]);
          captured.put(at, found);
          if (!fields[3].equals("-")) {
            names.put(at, fields[4]);
            sorted.put(
                at, new WriteCell(at, found, content(fields[3]), Optional.empty(), List.of()));
          }
        }
        case "hold" -> holds.add(new Hold(fields[1], fields[2]));
        case "replaceable" -> replaceable.add(fields[1]);
        default -> throw new AssertionError("bad fixture row: " + line);
      }
    }

    List<WriteCell> writes = List.copyOf(sorted.values());
    return new Input(top, captured, names, writes, registry(writes, names, holds, replaceable));
  }

  /// Encodes the supplied unit membership and holds as synthetic registry traits.
  private static Registry registry(
      List<WriteCell> writes,
      Map<Position, String> names,
      List<Hold> holds,
      Set<String> replaceable) {
    Map<String, Registry.Direction> partners = new HashMap<>();
    Map<String, Registry.Direction> support = new HashMap<>();
    for (WriteCell cell : writes) {
      Position above = Coordinates.offset(cell.at(), 0, 1, 0);
      if (names.get(cell.at()).equals(names.get(above))) {
        partners.put(cell.from().block(), Registry.Direction.UP);
      }
    }
    for (Hold hold : holds) addSupport(writes, names, hold, support);

    var blocks = new HashSet<>(replaceable);
    blocks.add(WriteCell.AIR.block());
    blocks.addAll(partners.keySet());
    blocks.addAll(support.keySet());
    Map<String, Registry.Family> families = new HashMap<>();
    var states = new Registry.States(Map.of(), Map.of());
    for (String block : blocks) {
      var traits =
          new Registry.Traits(
              false,
              rule(support.get(block)),
              rule(partners.get(block)),
              List.of(),
              replaceable.contains(block),
              false);
      families.put(block, new Registry.Family("minecraft", states, traits));
    }
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), families);
  }

  /// Makes a planned cell of the held unit depend on a neighboring cell of the holder.
  private static void addSupport(
      List<WriteCell> writes,
      Map<Position, String> names,
      Hold hold,
      Map<String, Registry.Direction> support) {
    for (WriteCell cell : writes) {
      if (hold.then().equals(names.get(cell.at()))) {
        for (Registry.Direction direction : Registry.Direction.values()) {
          Position from =
              Coordinates.offset(cell.at(), direction.dx(), direction.dy(), direction.dz());
          if (hold.first().equals(names.get(from))) {
            support.put(cell.to().block(), direction);
            return;
          }
        }
      }
    }
    throw new AssertionError("nonadjacent holder: " + hold);
  }

  private static List<Registry.Rule> rule(Registry.Direction direction) {
    return direction == null ? List.of() : List.of(new Registry.Rule(direction, Map.of()));
  }

  private static Content content(String token) {
    String[] parts = token.split("\\+", -1);
    Map<String, String> properties = parts.length == 1 ? Map.of() : Map.of("waterlogged", "true");
    return new Content.Plain(parts[0], properties);
  }

  private static Position position(String text) {
    String[] xyz = text.split(",", -1);
    return new Position(Long.parseLong(xyz[0]), Long.parseLong(xyz[1]), Long.parseLong(xyz[2]));
  }
}
