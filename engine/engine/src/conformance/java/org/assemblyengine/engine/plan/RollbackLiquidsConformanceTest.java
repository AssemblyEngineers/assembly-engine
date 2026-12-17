package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every plan case under `engine/conformance/fixtures/rollback-liquids` through the order
/// apply records and the rollback that follows it. A case states the units of an apply request by
/// the content their cells found and wrote and the units each holds back in the plan, so each is
/// mapped to a request and a registry dump whose support traits give the holds the case states: the
/// cells of a unit are a column from its lowest cell, and the cell of a unit that another holds
/// back writes content that has the other's cell as its support. The blocks that fall are the
/// `falls` lines of the vanilla pack's source.
///
/// The order is `RollbackOrder.of` over each stage's request. The receipt is written by the receipt
/// store and read back by its reader, and the rollback is the request the store builds for the done
/// receipt, with the units a live rollback leaves named in `left.txt`. A case whose named receipt
/// was written before the order was recorded has that member taken out of the receipt file. The
/// receipt cases and the reading cases run in the receipt package.
class RollbackLiquidsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "rollback-liquids");
  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1", "source.txt");
  private static final String PLAN = "p-0d8de32b011a9134";
  private static final String SERVER = "sandbox";
  private static final String DIMENSION = "minecraft:overworld";
  private static final long TICK = 1728600;
  private static final String HOLD = "hold";
  private static final Pattern ORDER = Pattern.compile("\"rollback_order\":\\[([0-9,]*)\\],");

  /// One unit of a case.
  private record Row(
      String name, Position lowest, List<Content> expect, List<Content> write, List<String> holds) {
    // A row of `units.txt`: name, lowest cell, found contents, written contents and holds.
    static Row of(String line) {
      String[] fields = line.split("\\|", -1);
      String[] at = fields[1].split(",", -1);
      List<String> holds = fields[4].equals("-") ? List.of() : List.of(fields[4].split(",", -1));

      return new Row(
          fields[0],
          new Position(Long.parseLong(at[0]), Long.parseLong(at[1]), Long.parseLong(at[2])),
          contents(fields[2]),
          contents(fields[3]),
          holds);
    }

    private static List<Content> contents(String field) {
      return Stream.of(field.split(";", -1)).map(BuiltCases::content).toList();
    }

    int cells() {
      return expect.size();
    }

    Position cell(int index) {
      return new Position(lowest.x(), lowest.y() + index, lowest.z());
    }
  }

  /// A plan case.
  ///
  /// @param stages the names of the units of each stage in order, one stage for a plan made without
  ///   `--stage`
  /// @param left the names of the units a live rollback leaves
  /// @param absent whether the named receipt was written before the order was recorded
  private record Plan(
      List<Row> rows,
      List<List<String>> stages,
      Set<String> left,
      boolean absent,
      Map<String, String> expected) {}

  /// What the case's units become: each unit's cells, with the content they write marked where
  /// another unit holds the unit back, and the registry dump that gives the marks their meaning.
  private record Mapped(
      Map<String, Row> byName, Map<String, List<Cell>> cells, Registry registry) {}

  @TestFactory
  Stream<DynamicTest> everyPlanCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(entry -> Files.exists(entry.resolve("units.txt")))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the rollback liquids fixtures hold no plan case");
    return cases.stream().map(each -> dynamicTest(each.getFileName().toString(), () -> run(each)));
  }

  private static void run(Path directory) throws IOException {
    Plan plan = plan(directory);
    Mapped mapped = mapped(plan.rows());
    Set<String> falling = falling();

    var requests = new ArrayList<List<List<Cell>>>();
    var orders = new ArrayList<List<Integer>>();
    for (List<String> stage : plan.stages()) {
      List<List<Cell>> units = stage.stream().map(mapped.cells()::get).toList();
      requests.add(units);
      orders.add(RollbackOrder.of(units, mapped.registry(), falling));
    }

    Path site = Files.createTempDirectory("rollback-liquids");
    try {
      var store = new ReceiptStore(site);
      var applied = new ArrayList<StoredReceipt>();
      for (int stage = 0; stage < requests.size(); stage++) {
        applied.add(apply(store, site, plan, stage, requests.get(stage), orders.get(stage)));
      }

      assertEquals(plan.expected().get("rollback_order"), recorded(site, applied, orders, plan));
      assertEquals(plan.expected().get("rollback"), rolledBack(store, applied, plan, mapped));
      assertInstanceOf(
          Reading.Accepted.class, store.read(), "a reader accepts the rollback receipts");
    } finally {
      delete(site);
    }
  }

  // The case's units, its stages (one stage of every unit without `stages.txt`), the units a live
  // rollback leaves, and whether the named receipt was written before the order was recorded.
  private static Plan plan(Path directory) throws IOException {
    List<Row> rows = lines(directory.resolve("units.txt")).stream().map(Row::of).toList();

    List<List<String>> stages = new ArrayList<>();
    if (Files.exists(directory.resolve("stages.txt"))) {
      for (String line : lines(directory.resolve("stages.txt"))) {
        stages.add(List.of(line.split(",", -1)));
      }
    } else {
      stages.add(rows.stream().map(Row::name).toList());
    }

    Set<String> left = new LinkedHashSet<>();
    if (Files.exists(directory.resolve("left.txt"))) {
      left.addAll(List.of(lines(directory.resolve("left.txt")).getFirst().split(",", -1)));
    }

    return new Plan(
        rows,
        stages,
        left,
        Files.exists(directory.resolve("receipt.txt")),
        expected(lines(directory.resolve("expected.txt"))));
  }

  private static Map<String, String> expected(List<String> lines) {
    var expected = new HashMap<String, String>();
    for (String line : lines) {
      int colon = line.indexOf(": ");
      expected.put(line.substring(0, colon), line.substring(colon + 2));
    }

    return expected;
  }

  // The blocks the gravity rule reads as falling: the `falls` lines of the vanilla pack's source.
  private static Set<String> falling() throws IOException {
    var falling = new TreeSet<String>();
    for (String line : lines(VANILLA)) {
      if (line.startsWith("falls ")) {
        falling.add(line.substring("falls ".length()));
      }
    }

    assertFalse(falling.isEmpty(), "the vanilla pack source lists no falling block");
    return falling;
  }

  // Each unit's cells, with the cell of a unit that another holds back marked with the direction
  // to the cell of the unit that holds it back, and the registry dump in which a mark is a support.
  private static Mapped mapped(List<Row> rows) {
    var byName = new LinkedHashMap<String, Row>();
    var writes = new LinkedHashMap<String, List<Content>>();
    for (Row row : rows) {
      byName.put(row.name(), row);
      writes.put(row.name(), new ArrayList<>(row.write()));
    }

    for (Row holder : rows) {
      for (String held : holder.holds()) {
        assertTrue(
            mark(holder, byName.get(held), writes.get(held)),
            holder.name() + " is next to no cell of " + held);
      }
    }

    var cells = new LinkedHashMap<String, List<Cell>>();
    var blocks = new TreeMap<String, Registry.Family>();
    for (Row row : rows) {
      var unit = new ArrayList<Cell>();
      for (int i = 0; i < row.cells(); i++) {
        Content write = writes.get(row.name()).get(i);
        unit.add(new Cell(row.cell(i), row.expect().get(i), write));
        blocks.put(row.expect().get(i).block(), supported());
        blocks.put(write.block(), supported());
      }
      cells.put(row.name(), unit);
    }

    return new Mapped(byName, cells, new Registry("1.20.1", Map.of("test", "1"), blocks));
  }

  // Marks the cell of `held` that is next to a cell of `holder` with the direction to it, which is
  // the support of what it writes. A unit has one cell next to the unit that holds it back.
  private static boolean mark(Row holder, Row held, List<Content> writes) {
    for (int i = 0; i < held.cells(); i++) {
      for (int j = 0; j < holder.cells(); j++) {
        for (Registry.Direction direction : Registry.Direction.values()) {
          Position a = held.cell(i);
          Position b = holder.cell(j);
          if (a.x() + direction.dx() == b.x()
              && a.y() + direction.dy() == b.y()
              && a.z() + direction.dz() == b.z()) {
            var was = (Content.Plain) writes.get(i);
            var properties = new LinkedHashMap<>(was.properties());
            assertNull(properties.put(HOLD, name(direction)), held.name() + " is held back twice");
            writes.set(i, new Content.Plain(was.block(), properties));
            return true;
          }
        }
      }
    }

    return false;
  }

  private static String name(Registry.Direction direction) {
    return direction.name().toLowerCase(Locale.ROOT);
  }

  // A block family whose `hold` property is `none` or a direction, with a support in that
  // direction, and none without it.
  private static Registry.Family supported() {
    var values = new ArrayList<String>(List.of("none"));
    var rules = new ArrayList<Registry.Rule>();
    for (Registry.Direction direction : Registry.Direction.values()) {
      values.add(name(direction));
      rules.add(new Registry.Rule(direction, Map.of(HOLD, name(direction))));
    }

    var states = new Registry.States(Map.of(HOLD, values), Map.of(HOLD, "none"));
    var traits = new Registry.Traits(false, rules, List.of(), List.of(), false, false);
    return new Registry.Family("test", states, traits);
  }

  // The apply receipt of a stage, done. A case whose receipt predates the order has the member
  // taken out of the file before the receipt is completed.
  private static StoredReceipt apply(
      ReceiptStore store,
      Path site,
      Plan plan,
      int stage,
      List<List<Cell>> units,
      List<Integer> order)
      throws IOException {
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, SERVER, List.of(), List.of(), List.of(), Optional.of(order));
    ReceiptStore.RequestBuilder builder =
        id -> new TransactionRequest(PLAN + ":" + id, DIMENSION, TICK, Map.of(), units);
    StoredReceipt prepared =
        plan.stages().size() > 1
            ? store.prepareStage(inputs, stage, new ReceiptStore.Review(Optional.empty()), builder)
            : store.prepare(inputs, builder);

    if (plan.absent()) {
      Path file = receiptFile(site, prepared);
      String text = Files.readString(file, StandardCharsets.UTF_8);
      Files.writeString(file, ORDER.matcher(text).replaceFirst(""), StandardCharsets.UTF_8);
    }

    var request = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();
    var state =
        new TransactionState(
            prepared.sentRequest().key(), request, cells, cells, new Progress.Done(TICK + 1));

    return store.complete(prepared, new StoredReceipt.Status.Done(state));
  }

  private static Path receiptFile(Path site, StoredReceipt receipt) {
    return site.resolve(ReceiptStore.RECEIPTS).resolve(receipt.id()).resolve("receipt.json");
  }

  // The `rollback_order` of the stages' receipts as their files hold it, which is what apply
  // computed, stages separated by semicolons, or `absent` when the receipts predate the order.
  private static String recorded(
      Path site, List<StoredReceipt> applied, List<List<Integer>> orders, Plan plan)
      throws IOException {
    var found = new ArrayList<String>();
    for (StoredReceipt receipt : applied) {
      Matcher member =
          ORDER.matcher(Files.readString(receiptFile(site, receipt), StandardCharsets.UTF_8));
      found.add(member.find() ? member.group(1) : "");
    }

    if (plan.absent()) {
      assertEquals(Collections.nCopies(applied.size(), ""), found);
      return "absent";
    }

    var computed = new ArrayList<String>();
    for (List<Integer> order : orders) {
      computed.add(order.stream().map(String::valueOf).collect(Collectors.joining(",")));
    }
    assertEquals(computed, found, "the receipts hold the order apply computed");

    return String.join(";", found);
  }

  // The names of the units each stage's rollback sends, in the order it sends them, the stages
  // last first and separated by semicolons.
  private static String rolledBack(
      ReceiptStore store, List<StoredReceipt> applied, Plan plan, Mapped mapped)
      throws IOException {
    Map<Position, String> names = new HashMap<>();
    for (Row row : mapped.byName().values()) {
      for (int i = 0; i < row.cells(); i++) {
        names.put(row.cell(i), row.name());
      }
    }

    var extras =
        new ReceiptStore.RollbackExtras(
            leftCells(plan, mapped), new ReceiptStore.Review(Optional.empty()));
    var rolled = new ArrayList<String>();
    for (StoredReceipt receipt : applied.reversed()) {
      StoredReceipt rollback = store.prepareRollback(receipt, SERVER, TICK + 400, Map.of(), extras);
      var sent = new ArrayList<String>();
      for (List<Cell> unit : store.request(rollback).units()) {
        sent.add(names.get(unit.getFirst().at()));
      }
      rolled.add(String.join(",", sent));
    }

    return String.join(";", rolled);
  }

  // The cells of the units a live rollback leaves, ascending by y, then z, then x.
  private static List<LeftCell> leftCells(Plan plan, Mapped mapped) {
    var positions = new ArrayList<Position>();
    for (String name : plan.left()) {
      Row row = mapped.byName().get(name);
      for (int i = 0; i < row.cells(); i++) {
        positions.add(row.cell(i));
      }
    }

    positions.sort(
        Comparator.comparingLong(Position::y)
            .thenComparingLong(Position::z)
            .thenComparingLong(Position::x));
    return positions.stream()
        .map(at -> new LeftCell(at.x(), at.y(), at.z(), LeftCause.CHANGED))
        .toList();
  }

  private static List<String> lines(Path file) throws IOException {
    String text = Files.readString(file, StandardCharsets.UTF_8);
    String trimmed = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;

    return List.of(trimmed.split("\n", -1));
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
