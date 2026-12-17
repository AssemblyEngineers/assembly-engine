package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/water-order` through the engine's own order
/// of the units of a plan, its stages and the rollback of its request. A case states the units of a
/// plan by the content their cells plan and the units each holds back, so each is mapped to the
/// inputs of `WriteOrder`: the cells of a unit are a column from its lowest cell, they are planned
/// with the content the case gives, and the content they replace is a block of a registry dump this
/// test builds, which gives a cell the partner that joins it to the cell above and the support that
/// holds back the unit the case names. The case's own found content plays no part, since the order
/// reads none of it. The liquid units are those whose cells plan content that `WriteOrder` takes
/// for a liquid. The blocks that fall are the `falls` lines of the vanilla pack's source, which is
/// where the families that the gravity rule reads come from.
///
/// The order is `WriteOrder.of`. The stages are `Staging.split` of that order. The rollback is the
/// request a `ReceiptStore` builds for the done receipt of the apply request, and a rollback of
/// stages is the rollback of each stage's receipt, the stages taken last first. The order of the
/// plan before the water order, and whether its bytes differ, are the validator's to derive, since
/// no code keeps the old order.
class WaterOrderConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "water-order");
  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1", "source.txt");
  private static final String PLAN = "p-e4747f74a8ae269a";
  private static final String SERVER = "sandbox";
  private static final String DIMENSION = "minecraft:overworld";
  private static final long TICK = 1728600;
  private static final String BLOCK = "test:cell_";

  /// One unit of a case.
  private record Row(String name, Position lowest, List<Content> planned, List<String> holds) {
    int cells() {
      return planned.size();
    }

    Position cell(int index) {
      return new Position(lowest.x(), lowest.y() + index, lowest.z());
    }
  }

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the water order fixtures hold no case");
    return cases.stream().map(each -> dynamicTest(each.getFileName().toString(), () -> run(each)));
  }

  private static void run(Path directory) throws IOException {
    List<Row> rows = rows(read(directory.resolve("units.txt")));
    Map<String, String> expected = lines(read(directory.resolve("expected.txt")));
    Path stage = directory.resolve("stage.txt");

    var capture = new WriteOrder.Capture(Long.MAX_VALUE, ignored -> Optional.of(WriteCell.AIR));
    var ordered =
        (WriteOrder.Result.Ordered) WriteOrder.of(cells(rows), registry(), falling(), capture);
    List<List<WriteCell>> order = ordered.units();
    Map<Position, String> names = names(rows);
    assertEquals(expected.get("liquid units"), liquidUnits(rows), "liquid units");
    assertEquals(expected.get("order"), join(named(order, names)), "order");

    if (Files.exists(stage)) {
      int most = Integer.parseInt(read(stage).strip());
      List<List<String>> stages = stages(most, order, names);
      assertEquals(expected.get("stages"), stagesText(stages), "stages");
      assertEquals(
          expected.get("rollback stages"), rollbackStages(order, stages, names), "rollback stages");
    } else {
      assertFalse(expected.containsKey("stages"), "a case with stages has a stage.txt");
    }

    assertEquals(expected.get("rollback"), rollback(order, names), "rollback");
  }

  // The blocks the gravity rule reads as falling in these cases: the `falls` lines of the source
  // of the vanilla pack, whose families declare the role the planner reads.
  private static Set<String> falling() throws IOException {
    var falling = new TreeSet<String>();
    for (String line : read(VANILLA).split("\n", -1)) {
      if (line.startsWith("falls ")) {
        falling.add(line.substring("falls ".length()));
      }
    }

    assertFalse(falling.isEmpty(), "the vanilla pack source lists no falling block");
    return falling;
  }

  // The rows of units.txt: name, lowest cell, planned contents, found contents, holds. The found
  // contents are read by the fixture check alone.
  private static List<Row> rows(String text) {
    var rows = new ArrayList<Row>();
    for (String line : text.split("\n", -1)) {
      String[] fields = line.split("\\|", -1);
      String[] at = fields[1].split(",", -1);
      var planned = new ArrayList<Content>();
      for (String content : fields[2].split(";", -1)) {
        planned.add(BuiltCases.content(content));
      }

      List<String> holds = fields[4].equals("-") ? List.of() : List.of(fields[4].split(",", -1));
      rows.add(
          new Row(
              fields[0],
              new Position(Long.parseLong(at[0]), Long.parseLong(at[1]), Long.parseLong(at[2])),
              planned,
              holds));
    }

    return rows;
  }

  private static Map<String, String> lines(String text) {
    var lines = new HashMap<String, String>();
    for (String line : text.split("\n", -1)) {
      int colon = line.indexOf(": ");
      lines.put(line.substring(0, colon), line.substring(colon + 2));
    }

    return lines;
  }

  /// The cell of a row that is next to a cell of the other row, and the direction to it.
  private record Meeting(int cell, Registry.Direction toward) {}

  private static Optional<Meeting> meeting(Row from, Row to) {
    for (int i = 0; i < from.cells(); i++) {
      for (int j = 0; j < to.cells(); j++) {
        Position a = from.cell(i);
        Position b = to.cell(j);
        for (Registry.Direction direction : Registry.Direction.values()) {
          if (a.x() + direction.dx() == b.x()
              && a.y() + direction.dy() == b.y()
              && a.z() + direction.dz() == b.z()) {
            return Optional.of(new Meeting(i, direction));
          }
        }
      }
    }

    return Optional.empty();
  }

  // The name of the block a cell replaces: it has the cell above as its partner unless it is the
  // top cell of a unit of more cells than one, which has the cell below, and it has as its support
  // the cell of the unit it holds back, if its cell is the one that meets that unit.
  private static String replaced(Row row, int index, Map<Integer, Registry.Direction> supports) {
    String partner = row.cells() == 1 ? "none" : index < row.cells() - 1 ? "up" : "down";
    Registry.Direction support = supports.get(index);

    return BLOCK + partner + "_" + (support == null ? "none" : name(support));
  }

  private static String name(Registry.Direction direction) {
    return direction.name().toLowerCase(Locale.ROOT);
  }

  // The direction of the support of each cell of the row, by cell index, so that the row holds back
  // the rows it names. Each held row needs a cell of its own that is next to it.
  private static Map<Integer, Registry.Direction> supports(Row row, Map<String, Row> byName) {
    var supports = new TreeMap<Integer, Registry.Direction>();
    for (String held : row.holds()) {
      Optional<Meeting> meeting = meeting(row, byName.get(held));
      assertTrue(meeting.isPresent(), row.name() + " is next to no cell of " + held);
      Meeting at = meeting.get();
      assertNull(
          supports.put(at.cell(), at.toward()), row.name() + " holds two units back from one cell");
    }

    return supports;
  }

  private static Map<String, Row> byName(List<Row> rows) {
    return rows.stream().collect(Collectors.toMap(Row::name, row -> row));
  }

  // The write cells of the rows from the bottom up, by y, then z, then x.
  private static List<WriteCell> cells(List<Row> rows) {
    Map<String, Row> byName = byName(rows);
    var cells = new ArrayList<WriteCell>();
    for (Row row : rows) {
      Map<Integer, Registry.Direction> supports = supports(row, byName);
      for (int i = 0; i < row.cells(); i++) {
        Content from = new Content.Plain(replaced(row, i, supports), Map.of());
        cells.add(
            new WriteCell(row.cell(i), from, row.planned().get(i), Optional.empty(), List.of()));
      }
    }

    cells.sort(
        Comparator.comparingLong((WriteCell cell) -> cell.at().y())
            .thenComparingLong(cell -> cell.at().z())
            .thenComparingLong(cell -> cell.at().x()));
    return cells;
  }

  // The registry dump of the blocks the cells replace: one for each partner and support a cell can
  // have, with the partner and support it names and no properties.
  private static Registry registry() {
    var directions = new ArrayList<String>(List.of("none"));
    for (Registry.Direction direction : Registry.Direction.values()) {
      directions.add(name(direction));
    }

    var blocks = new TreeMap<String, Registry.Family>();
    for (String partner : List.of("none", "up", "down")) {
      for (String support : directions) {
        var traits =
            new Registry.Traits(false, rules(support), rules(partner), List.of(), false, false);
        blocks.put(
            BLOCK + partner + "_" + support,
            new Registry.Family("test", new Registry.States(Map.of(), Map.of()), traits));
      }
    }

    return new Registry("1.20.1", Map.of("test", "1"), blocks);
  }

  // The one rule that gives every state a direction, or none for `none`.
  private static List<Registry.Rule> rules(String direction) {
    if (direction.equals("none")) {
      return List.of();
    }

    return List.of(
        new Registry.Rule(
            Registry.Direction.valueOf(direction.toUpperCase(Locale.ROOT)), Map.of()));
  }

  // The name of each row by the position of each of its cells.
  private static Map<Position, String> names(List<Row> rows) {
    var names = new HashMap<Position, String>();
    for (Row row : rows) {
      for (int i = 0; i < row.cells(); i++) {
        names.put(row.cell(i), row.name());
      }
    }

    return names;
  }

  private static String liquidUnits(List<Row> rows) {
    var liquid = new TreeSet<String>();
    for (Row row : rows) {
      if (row.planned().stream().anyMatch(WriteOrder::holdsLiquid)) {
        liquid.add(row.name());
      }
    }

    return liquid.isEmpty() ? "-" : String.join(",", liquid);
  }

  private static List<String> named(List<List<WriteCell>> units, Map<Position, String> names) {
    return units.stream().map(unit -> names.get(unit.getFirst().at())).toList();
  }

  private static String join(List<String> names) {
    return String.join(",", names);
  }

  // The stages `--stage` makes of the units, each as the names of its units.
  private static List<List<String>> stages(
      int most, List<List<WriteCell>> order, Map<Position, String> names) {
    Outcome<Staging> split = Staging.split(most, order);
    assertTrue(split instanceof Outcome.Done<Staging>, "the stage bound fits every unit");

    var stages = new ArrayList<List<String>>();
    int next = 0;
    for (int count : ((Outcome.Done<Staging>) split).value().stages()) {
      stages.add(named(order.subList(next, next + count), names));
      next += count;
    }

    return stages;
  }

  private static String stagesText(List<List<String>> stages) {
    return stages.stream().map(WaterOrderConformanceTest::join).collect(Collectors.joining(";"));
  }

  // The request that sends the units in order, each cell writing its planned content and
  // expecting the content it replaces.
  private static TransactionRequest request(String id, List<List<WriteCell>> units) {
    var request = new ArrayList<List<Cell>>();
    for (List<WriteCell> unit : units) {
      var cells = new ArrayList<Cell>();
      for (WriteCell cell : unit) {
        var at =
            new org.assemblyengine.sync.protocol.Position(
                cell.at().x(), cell.at().y(), cell.at().z());
        cells.add(new Cell(at, cell.from(), cell.to()));
      }
      request.add(cells);
    }

    return new TransactionRequest(PLAN + ":" + id, DIMENSION, TICK, Map.of(), request);
  }

  // The units of the rollback receipt of a done receipt, in the order the rollback sends them.
  private static List<String> undone(
      ReceiptStore store, StoredReceipt applied, Map<Position, String> names) throws IOException {
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, TICK + 400, Map.of());
    var undone = new ArrayList<String>();
    for (List<Cell> unit : store.request(rollback).units()) {
      Cell cell = unit.getFirst();
      undone.add(names.get(new Position(cell.at().x(), cell.at().y(), cell.at().z())));
    }

    return undone;
  }

  // The receipt done, as one written before the rollback order was recorded: its file has no
  // `rollback_order`, so the rollback it gets is the reverse order that these cases fix.
  private static StoredReceipt done(ReceiptStore store, Path site, StoredReceipt prepared)
      throws IOException {
    Path file = site.resolve(ReceiptStore.RECEIPTS).resolve(prepared.id()).resolve("receipt.json");
    String text = Files.readString(file, StandardCharsets.UTF_8);
    Files.writeString(file, text.replaceFirst("\"rollback_order\":\\[[0-9,]*\\],", ""));

    var request = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();
    var state =
        new TransactionState(
            prepared.sentRequest().key(), request, cells, cells, new Progress.Done(TICK + 1));

    return store.complete(prepared, new StoredReceipt.Status.Done(state));
  }

  private static String rollback(List<List<WriteCell>> order, Map<Position, String> names)
      throws IOException {
    Path site = Files.createTempDirectory("water-order");
    try {
      var store = new ReceiptStore(site);
      StoredReceipt prepared = store.prepare(PLAN, SERVER, List.of(), id -> request(id, order));

      return join(undone(store, done(store, site, prepared), names));
    } finally {
      delete(site);
    }
  }

  // A rollback of stages: each stage's receipt is rolled back, last stage first.
  private static String rollbackStages(
      List<List<WriteCell>> order, List<List<String>> stages, Map<Position, String> names)
      throws IOException {
    Path site = Files.createTempDirectory("water-order");
    try {
      var store = new ReceiptStore(site);
      var applied = new ArrayList<StoredReceipt>();
      int next = 0;
      for (int stage = 0; stage < stages.size(); stage++) {
        List<List<WriteCell>> units = order.subList(next, next + stages.get(stage).size());
        next += units.size();
        StoredReceipt prepared =
            store.prepareStage(
                new ReceiptStore.ApplyInputs(
                    PLAN, SERVER, List.of(), List.of(), List.of(), Optional.empty()),
                stage,
                new ReceiptStore.Review(Optional.empty()),
                id -> request(id, units));
        applied.add(done(store, site, prepared));
      }

      var rolled = new ArrayList<String>();
      for (StoredReceipt receipt : applied.reversed()) {
        rolled.add(join(undone(store, receipt, names)));
      }

      return String.join(";", rolled);
    } finally {
      delete(site);
    }
  }

  private static String read(Path file) throws IOException {
    String text = Files.readString(file, StandardCharsets.UTF_8);
    return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
