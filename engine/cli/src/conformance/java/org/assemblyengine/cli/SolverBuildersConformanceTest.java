package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.OwnBlocksComplete;
import org.assemblyengine.authoring.api.OwnBlocksReason;
import org.assemblyengine.authoring.api.OwnBlocksUnavailable;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.solve.BuilderQueries;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Asks which element built each block, which blocks the target wrote and what each cell held
/// before the design built there, through the solver's problem, on sites whose receipts and
/// ownership index each case describes, and replays the context that the questions leave. Every
/// expected answer, recorded context and freshness is written in the case.
class SolverBuildersConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final String COMPONENT = "fixture.lights";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final JsonArray EMPTY = new JsonArray(List.of());

  @TempDir Path directory;

  @TestFactory
  List<DynamicTest> checksEveryBuilderCase() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    List<Path> cases;
    try (var files = Files.list(FIXTURES.resolve("solver-builders"))) {
      cases = files.filter(Files::isDirectory).sorted().toList();
    }
    for (Path group : cases) {
      List<String> lines = Files.readAllLines(group.resolve("cases.jsonl"), StandardCharsets.UTF_8);
      assertFalse(lines.isEmpty(), group.toString());
      for (String line : lines) {
        var row = object(parse(line));
        String id = group.getFileName() + "/" + text(row.get("id"));
        assertFalse(names(row.get("requirements")).isEmpty(), id);
        tests.add(DynamicTest.dynamicTest(id, () -> check(id, row)));
      }
    }
    assertFalse(tests.isEmpty());
    return tests;
  }

  /// A solver may ask cell by cell, so the index is read at the first question and not again, and
  /// the one request that wrote both lamps serves the second question, though only the first lamp
  /// had been asked about when it was read.
  @Test
  void readsTheStoreOnceForAllQuestions() throws IOException {
    var row =
        object(
            parse(
                """
                {"design":{"arch":[],"post":[],"bridge":[]},\
                "history":[{"plan":"p-0000000000000001","shares":[\
                ["arch",null,[[0,64,0,"minecraft:stone"]]],\
                ["post",null,[[1,64,0,"minecraft:stone"]]]]}],\
                "world":[[0,64,0,"minecraft:stone"],[1,64,0,"minecraft:stone"]]}\
                """));
    materialize(row, directory);
    var problem = problem(directory, binding(row, row), "bridge", world(row));
    var first = new Position(0, 64, 0);
    var second = new Position(1, 64, 0);

    assertEquals(Set.of(first), problem.builders(List.of(first)).keySet());
    delete(directory.resolve("index"));
    assertEquals(Set.of(first, second), problem.builders(List.of(first, second)).keySet());
  }

  /// Both queries are answered from one reading of the store, whichever asks first.
  @Test
  void readsTheStoreOnceForBothQueries() throws IOException {
    var row =
        object(
            parse(
                """
                {"design":{"arch":[],"bridge":[]},\
                "history":[{"plan":"p-0000000000000001","shares":[\
                ["arch",null,[[0,64,0,"minecraft:stone"]]],\
                ["bridge",null,[[1,64,0,"minecraft:stone"],[2,64,0,"minecraft:stone"]]]]}],\
                "world":[[0,64,0,"minecraft:stone"],[1,64,0,"minecraft:stone"],\
                [2,64,0,"minecraft:stone"]]}\
                """));
    materialize(row, directory);
    var problem = problem(directory, binding(row, row), "bridge", world(row));
    var theirs = new Position(0, 64, 0);
    var first = new Position(1, 64, 0);
    var second = new Position(2, 64, 0);

    assertEquals(Set.of(first), problem.ownBlocks(List.of(first)));
    delete(directory.resolve("index"));
    assertEquals(Set.of(theirs), problem.builders(List.of(theirs, first)).keySet());
    assertEquals(Set.of(first, second), problem.ownBlocks(List.of(theirs, first, second)));
  }

  /// First blocks are answered from the same reading of the store as the other queries.
  @Test
  void readsTheStoreOnceForFirstBlocksToo() throws IOException {
    var row =
        object(
            parse(
                """
                {"design":{"arch":[],"bridge":[]},\
                "history":[{"plan":"p-0000000000000001","shares":[\
                ["arch",null,[[0,64,0,"minecraft:stone"],[1,64,0,"minecraft:stone"]]]]}],\
                "world":[[0,64,0,"minecraft:stone"],[1,64,0,"minecraft:stone"]]}\
                """));
    materialize(row, directory);
    var problem = problem(directory, binding(row, row), "bridge", world(row));
    var first = new Position(0, 64, 0);
    var second = new Position(1, 64, 0);

    assertEquals(Set.of(first), problem.firstBlocks(List.of(first)).keySet());
    delete(directory.resolve("index"));
    assertEquals(Set.of(second), problem.builders(List.of(second)).keySet());
    assertEquals(Set.of(first, second), problem.firstBlocks(List.of(first, second)).keySet());
  }

  private void check(String id, Map<String, JsonValue> row) throws IOException {
    if (checkedContext(row)) return;
    Path site = Files.createDirectories(directory.resolve(id));
    materialize(row, site);
    var binding = binding(row, row);
    String target = text(row.get("target"));
    var problem = problem(site, binding, target, world(row));
    if (row.containsKey("whole")) {
      checkWhole(row, problem);
      return;
    }

    if (row.containsKey("refuses")) checkRefusal(problem::builders, text(row.get("refuses")));
    if (row.containsKey("ownRefuses")) {
      checkRefusal(problem::ownBlocks, text(row.get("ownRefuses")));
    }
    if (row.containsKey("firstRefuses")) {
      checkRefusal(problem::firstBlocks, text(row.get("firstRefuses")));
    }
    var asked = new ArrayList<Position>();
    for (List<Position> positions : calls(row, "calls")) {
      asked.addAll(positions);
      checkAnswer(row, positions, problem.builders(positions));
    }
    var askedOwn = new ArrayList<Position>();
    for (List<Position> positions : calls(row, "ownCalls")) {
      askedOwn.addAll(positions);
      checkOwn(row, positions, problem.ownBlocks(positions));
    }
    var askedFirst = new ArrayList<Position>();
    for (List<Position> positions : calls(row, "firstCalls")) {
      askedFirst.addAll(positions);
      checkFirst(row, positions, problem.firstBlocks(positions));
    }
    byte[] context = problem.context(new Name("answer"));
    var recorded = object(parse(new String(context, StandardCharsets.UTF_8)));
    checkRecorded(row, asked, askedOwn, askedFirst, recorded);
    if (row.containsKey("after")) checkReplay(row, context, target, site);
  }

  /// The complete question records its own digest instead of individual world reads.
  private static void checkWhole(Map<String, JsonValue> row, WorkerProblem problem) {
    var expected = object(row.get("whole"));
    var actual = problem.ownBlocks();
    assertEquals(actual, problem.ownBlocks());
    if (row.containsKey("positions")) {
      assertEquals(new OwnBlocksComplete(positions(row.get("positions"))), actual);
    } else {
      var cell = expected.get("cell");
      assertEquals(
          new OwnBlocksUnavailable(
              OwnBlocksReason.valueOf(text(expected.get("reason"))),
              cell == JsonNull.NULL ? Optional.empty() : Optional.of(position(cell))),
          actual);
    }
    byte[] context = problem.context(new Name("answer"));
    var recorded = object(parse(new String(context, StandardCharsets.UTF_8)));
    assertEquals(row.get("whole"), recorded.get(WholeOwnership.KEY));
    assertFalse(recorded.containsKey("world"));
    var envelope = SolvedData.read(SolvedData.write(context, new byte[0])).orElseThrow();
    assertEquals(WholeOwnership.read(row.get("whole")), envelope.wholeOwnership().orElseThrow());
  }

  /// Whether the row is one about a context alone, which is then checked.
  private static boolean checkedContext(Map<String, JsonValue> row) {
    var keys =
        Map.of("context", "builders", "ownContext", "ownBlocks", "firstContext", "firstBlocks");
    for (var key : new TreeMap<>(keys).entrySet()) {
      if (row.containsKey(key.getKey())) {
        checkContext(row, key.getValue(), row.get(key.getKey()));
        return true;
      }
    }
    return false;
  }

  private static List<List<Position>> calls(Map<String, JsonValue> row, String key) {
    return array(row.getOrDefault(key, EMPTY)).stream()
        .map(SolverBuildersConformanceTest::positions)
        .toList();
  }

  /// The first blocks of one call are those of the case at its positions, in the order y, z, x.
  private static void checkFirst(
      Map<String, JsonValue> row, List<Position> positions, Map<Position, BlockState> actual) {
    var expected = new LinkedHashMap<Position, BlockState>();
    array(row.get("first")).stream()
        .map(SolverBuildersConformanceTest::array)
        .sorted(Comparator.comparing(entry -> position(entry.getFirst()), layers()))
        .filter(entry -> positions.contains(position(entry.getFirst())))
        .forEach(entry -> expected.put(position(entry.getFirst()), state(entry.getLast())));
    assertEquals(expected, actual);
    assertEquals(List.copyOf(expected.keySet()), List.copyOf(actual.keySet()));
    assertThrows(UnsupportedOperationException.class, actual::clear);
  }

  private static BlockState state(JsonValue raw) {
    var fields = array(raw);
    var properties = new LinkedHashMap<String, String>();
    object(fields.getLast()).forEach((name, value) -> properties.put(name, text(value)));
    return new BlockState(text(fields.getFirst()), properties);
  }

  private static List<Position> positions(JsonValue raw) {
    return array(raw).stream().map(SolverBuildersConformanceTest::position).toList();
  }

  /// The own blocks of one call are those of the case at its positions, in the order y, z, x.
  private static void checkOwn(
      Map<String, JsonValue> row, List<Position> positions, Set<Position> actual) {
    var expected =
        positions(row.get("own")).stream().sorted(layers()).filter(positions::contains).toList();
    assertEquals(expected, List.copyOf(actual));
    assertThrows(UnsupportedOperationException.class, actual::clear);
  }

  /// The answers of one call are those of the case at its positions, in the order y, z, x.
  private static void checkAnswer(
      Map<String, JsonValue> row, List<Position> positions, Map<Position, Builder> actual) {
    var expected = new LinkedHashMap<Position, Builder>();
    array(row.get("answers")).stream()
        .map(SolverBuildersConformanceTest::array)
        .sorted(Comparator.comparing(answer -> position(answer.getFirst()), layers()))
        .filter(answer -> positions.contains(position(answer.getFirst())))
        .forEach(answer ->
            expected.put(
                position(answer.getFirst()),
                new Builder(new Name(text(answer.get(1))), answer.get(2) == JsonBoolean.TRUE)));
    assertEquals(expected, actual);
    assertEquals(List.copyOf(expected.keySet()), List.copyOf(actual.keySet()));
    assertThrows(UnsupportedOperationException.class, actual::clear);
  }

  private static Comparator<Position> layers() {
    return Comparator.comparingLong(Position::y)
        .thenComparingLong(Position::z)
        .thenComparingLong(Position::x);
  }

  /// A refused call records nothing, so the calls after it answer as they would alone.
  private static void checkRefusal(Consumer<List<Position>> query, String refusal) {
    var origin = new Position(0, 64, 0);
    switch (refusal) {
      case "null list" -> assertThrows(NullPointerException.class, () -> query.accept(null));
      case "null position" -> {
        var positions = Arrays.asList(new Position[] {origin, origin});
        positions.set(1, null);
        assertThrows(NullPointerException.class, () -> query.accept(positions));
      }
      case "out of range" ->
          assertThrows(
              IllegalArgumentException.class,
              () -> query.accept(List.of(origin, new Position(1L << 32, 64, 0))));
      default -> throw new AssertionError(refusal);
    }
  }

  /// Each asked position is a state read of the context, and `builders`, `ownBlocks` and
  /// `firstBlocks` are the case's, when it gives them. A query that asked about no cell records
  /// nothing.
  private static void checkRecorded(
      Map<String, JsonValue> row,
      List<Position> asked,
      List<Position> askedOwn,
      List<Position> askedFirst,
      Map<String, JsonValue> context) {
    var reads =
        context.containsKey("world") ? stateReads(context.get("world")) : List.<Position>of();
    assertEquals(
        Stream.of(asked, askedOwn, askedFirst)
            .flatMap(List::stream)
            .distinct()
            .sorted(layers())
            .toList(),
        reads);
    assertEquals(!asked.isEmpty(), context.containsKey("builders"));
    assertEquals(!askedOwn.isEmpty(), context.containsKey("ownBlocks"));
    assertEquals(!askedFirst.isEmpty(), context.containsKey("firstBlocks"));
    checkRows(row, "recorded", context.get("builders"));
    checkRows(row, "ownRecorded", context.get("ownBlocks"));
    checkRows(row, "firstRecorded", context.get("firstBlocks"));
  }

  /// The cells of the runs whose entry holds a state.
  private static List<Position> stateReads(JsonValue world) {
    var record = object(world);
    var entries = array(record.get("cells"));
    var reads = new ArrayList<Position>();
    for (JsonValue raw : array(record.get("runs"))) {
      var run = array(raw).stream().map(value -> ((JsonInteger) value).value()).toList();
      if (!object(entries.get(run.get(4).intValue())).containsKey("state")) continue;
      for (long y = run.get(2); y < run.get(2) + run.get(3); y++) {
        reads.add(new Position(run.get(0), y, run.get(1)));
      }
    }
    return reads.stream().sorted(layers()).toList();
  }

  private static void checkRows(
      Map<String, JsonValue> row, String key, @Nullable JsonValue actual) {
    if (!row.containsKey(key)) return;
    JsonValue recorded = row.get(key);
    assertEquals(
        recorded == JsonNull.NULL ? Optional.empty() : Optional.of(recorded),
        Optional.ofNullable(actual));
  }

  /// Compares the saved context with the world, the design and the store that a later plan has. A
  /// plan has no store at hand without a snapshot. `confirms` is what the store alone says, apart
  /// from the recorded reads and the design.
  private void checkReplay(Map<String, JsonValue> row, byte[] context, String target, Path site)
      throws IOException {
    var after = object(row.get("after"));
    if (after.containsKey("history")) applyHistory(after.get("history"), site);
    if (after.containsKey("builds")) build(after.get("builds"), new BuilderSite(site.toRealPath()));
    if (after.containsKey("rollback")) rollback(text(after.get("rollback")), site);
    spoil(after, site);
    var later = new LinkedHashMap<>(row);
    later.putAll(after);
    var captured = world(later);
    var binding = binding(row, later);
    String element = text(later.getOrDefault("target", new JsonString(target)));
    var envelope = SolvedData.read(SolvedData.write(context, new byte[0]), captured).orElseThrow();

    var elements = BuilderQueries.extensionElements(binding);
    var store =
        row.containsKey("builds")
            ? captured.builtCells(WorldLayout.open(site), elements)
            : captured.builtCells(site, elements);
    boolean confirmed = store.map(cells -> confirmed(envelope, element, cells)).orElse(true);
    if (row.containsKey("confirms")) {
      assertEquals(row.get("confirms") == JsonBoolean.TRUE, confirmed, "the store");
    }
    boolean fresh =
        envelope.worldMatches() && envelope.buildersMatch(binding, element) && confirmed;
    assertEquals(text(row.get("status")).equals("fresh"), fresh);
  }

  private static boolean confirmed(
      SolvedData.Envelope envelope, String element, CapturedWorld.BuiltCells cells) {
    return envelope
            .builders()
            .map(saved -> saved.storeMatches(element, cells::writers))
            .orElse(true)
        && envelope
            .firstBlocks()
            .map(saved -> saved.storeMatches(cells::firstBlocks, cells::stillFirst))
            .orElse(true);
  }

  /// Rolls back a receipt of the case's builds.
  private static void rollback(String receipt, Path site) throws IOException {
    var described =
        object(
            parse(
                Files.readString(
                        site.resolve(WorldHistoryCases.ENTRIES)
                            .resolve(receipt)
                            .resolve("receipt.json"))
                    .strip()));
    new BuilderSite(site.toRealPath()).rollback(receipt, text(described.get("plan_id")));
  }

  /// A context that has the constraints, the case's rows under the key and its member defaults, if
  /// it gives any, reads or does not.
  private static void checkContext(Map<String, JsonValue> row, String key, JsonValue rows) {
    var origin = new JsonArray(List.of(new JsonInteger(0), new JsonInteger(0), new JsonInteger(0)));
    var fields =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "bounds",
                new JsonArray(List.of(origin, origin)),
                key,
                rows,
                "groups",
                EMPTY,
                "member",
                new JsonString("answer"),
                "protections",
                EMPTY));
    if (row.containsKey("memberDefaults")) {
      fields.put("memberDefaults", row.get("memberDefaults"));
    }
    byte[] context = CanonicalJson.write(new JsonObject(fields));
    assertEquals(
        text(row.get("status")).equals("valid"),
        SolvedData.read(SolvedData.write(context, new byte[0])).isPresent());
  }

  /// Makes the site's receipts and index from the case's history, its fixture store or its builds,
  /// and then damages or removes the index as the case says.
  private void materialize(Map<String, JsonValue> row, Path site) throws IOException {
    if (row.containsKey("history")) applyHistory(row.get("history"), site);
    if (row.containsKey("store")) copyStore(object(row.get("store")), site);
    if (row.containsKey("builds")) build(row.get("builds"), BuilderSite.installWorld(site));
    spoil(row, site);
  }

  /// Damages, removes or brings back parts of the site's store, as the row says: its `index`, the
  /// request of its first receipt under `receipts`, and the stored `plans`, which can be removed or
  /// have manifests that are there and cannot be opened.
  private static void spoil(Map<String, JsonValue> row, Path site) throws IOException {
    if (row.containsKey("index")) spoilIndex(text(row.get("index")), site);
    if (row.containsKey("receipts")) {
      assertEquals("unreadable", text(row.get("receipts")));
      Path request = site.resolve("receipts/r-000000000001/request.json");
      assertTrue(request.toFile().setReadable(false));
    }
    if (row.containsKey("plans")) spoilPlans(text(row.get("plans")), site);
  }

  private static void spoilPlans(String how, Path site) throws IOException {
    Path plans =
        site.resolve(Files.exists(site.resolve("world.ae")) ? ".ae-world/plans" : ".ae/plans");
    if (how.equals("absent")) {
      delete(plans);
      return;
    }
    assertTrue(how.equals("unopenable") || how.equals("openable"), how);
    List<Path> manifests;
    try (var listed = Files.list(plans)) {
      manifests = listed.map(plan -> plan.resolve("manifest.json")).sorted().toList();
    }
    for (Path manifest : manifests) {
      assertTrue(manifest.toFile().setReadable(how.equals("openable")));
    }
  }

  private static void spoilIndex(String how, Path site) throws IOException {
    Path index =
        site.resolve(
            Files.exists(site.resolve("world.ae")) ? WorldHistoryCases.OWNERSHIP : "index");
    Path aside = index.resolveSibling("index.aside");
    switch (how) {
      case "damaged" -> Files.writeString(index.resolve("manifest.json"), "{");
      case "absent" -> delete(index);
      case "aside" -> Files.move(index, aside);
      case "back" -> Files.move(aside, index);
      default -> throw new AssertionError(how);
    }
  }

  private void applyHistory(JsonValue history, Path site) throws IOException {
    for (JsonValue entry : array(history)) {
      var applied = object(entry);
      var masked = new LinkedHashMap<String, List<String>>();
      object(applied.getOrDefault("masks", new JsonObject(Map.of())))
          .forEach((block, properties) -> masked.put(block, names(properties)));
      var shares = new ArrayList<IndexSites.Share>();
      var unowned = new ArrayList<IndexSites.Block>();
      for (JsonValue raw : array(applied.get("shares"))) {
        var share = array(raw);
        Optional<String> claim =
            share.get(1) == JsonNull.NULL ? Optional.empty() : Optional.of(text(share.get(1)));
        if (share.get(0) == JsonNull.NULL) {
          unowned.addAll(written(share.get(2)));
        } else {
          shares.add(new IndexSites.Share(text(share.get(0)), claim, written(share.get(2))));
        }
      }
      var ground =
          new IndexSites.Ground(
              written(applied.getOrDefault("found", EMPTY)),
              unowned,
              names(applied.getOrDefault("releases", EMPTY)));
      var merge =
          switch (text(applied.getOrDefault("merge", new JsonString("merged")))) {
            case "merged" -> IndexSites.Merge.MERGED;
            case "unmerged" -> IndexSites.Merge.UNMERGED;
            case "pending" -> IndexSites.Merge.PENDING;
            case "not ended" -> IndexSites.Merge.NOT_ENDED;
            default -> throw new AssertionError(entry.toString());
          };
      IndexSites.applied(
          site,
          text(applied.get("plan")),
          text(applied.getOrDefault("dimension", new JsonString(OVERWORLD))),
          masked,
          shares,
          ground,
          merge);
    }
  }

  private static List<IndexSites.Block> written(JsonValue rows) {
    return blocks(rows).stream()
        .map(block ->
            new IndexSites.Block(
                (int) block.x(),
                (int) block.y(),
                (int) block.z(),
                block.block(),
                block.properties(),
                block.payload()))
        .toList();
  }

  private static void copyStore(Map<String, JsonValue> store, Path site) throws IOException {
    copy(FIXTURES.resolve(text(store.get("receipts"))), site.resolve("receipts"));
    copy(FIXTURES.resolve(text(store.get("index"))), site.resolve("index"));
    copy(FIXTURES.resolve(text(store.get("plans"))), site.resolve(".ae/plans"));
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.walk(from)) {
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        Path copied = to.resolve(from.relativize(file));
        Files.createDirectories(copied.getParent());
        Files.copy(file, copied);
      }
    }
  }

  private static void delete(Path tree) throws IOException {
    try (Stream<Path> files = Files.walk(tree)) {
      for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(file);
      }
    }
  }

  /// Takes each step in turn on the world the case says stands then. A step with `accept` accepts
  /// that world's drift, one with `rollback` rolls a receipt back, and any other plans and applies
  /// its design of lamps, of cells of the kernel and of cells that adopt what stands, one cell to a
  /// stage when the step is `staged`.
  private static void build(JsonValue builds, BuilderSite built) throws IOException {
    for (JsonValue raw : array(builds)) {
      var step = object(raw);
      if (step.containsKey("rollback")) {
        rollback(text(step.get("rollback")), built.root());
      } else if (step.containsKey("accept")) {
        accept(blocks(step.get("accept")), built);
      } else {
        built.design(design(step));
        String snapshot = built.snapshot(blocks(step.get("world")));
        if (step.containsKey("staged")) {
          built.buildInStages(snapshot);
        } else {
          built.build(snapshot);
        }
      }
    }
    // Verify the retained request bytes and their receipt identities before a case damages them.
    var history = new ReceiptStore(WorldLayout.open(built.root())).checked();
    assertTrue(history instanceof Outcome.Done<?>, history::toString);
  }

  private static void accept(List<BuilderSite.Placed> world, BuilderSite built) throws IOException {
    var run =
        CaseFiles.run(
            List.of("index", "accept-drift", "--snapshot", built.laterSnapshot(world)),
            built.root());
    assertEquals(0, run.status(), run::printed);
  }

  private static String[] design(Map<String, JsonValue> step) {
    var design = new ArrayList<String>();
    for (JsonValue element : array(step.getOrDefault("lamps", EMPTY))) {
      var fields = array(element);
      String kind = fields.size() > 3 ? text(fields.get(3)) : "lamps";
      design.add("%s %s { %s }".formatted(kind, text(fields.get(0)), box(fields)));
    }
    for (var cells : List.of(Map.entry("cells", ""), Map.entry("adopting", " adopt = in_place"))) {
      for (JsonValue element : array(step.getOrDefault(cells.getKey(), EMPTY))) {
        var fields = array(element);
        design.add(
            "cells %s { %s block = \"%s\"%s }"
                .formatted(
                    text(fields.get(0)), box(fields), text(fields.get(3)), cells.getValue()));
      }
    }
    return design.toArray(String[]::new);
  }

  /// The box of an element written as its name and two corners.
  private static String box(List<JsonValue> fields) {
    return "box = { min = %s max = %s }".formatted(corner(fields.get(1)), corner(fields.get(2)));
  }

  private static String corner(JsonValue raw) {
    var at = position(raw);
    return "[" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }

  /// The blocks written as `[x, y, z, block]`, then the properties when the block has any, then its
  /// payload when it has one.
  private static List<BuilderSite.Placed> blocks(JsonValue rows) {
    var blocks = new ArrayList<BuilderSite.Placed>();
    for (JsonValue raw : array(rows)) {
      var fields = array(raw);
      var properties = new LinkedHashMap<String, String>();
      if (fields.size() > 4) {
        object(fields.get(4)).forEach((name, value) -> properties.put(name, text(value)));
      }
      Optional<String> payload =
          fields.size() > 5 ? Optional.of(text(fields.get(5))) : Optional.empty();
      blocks.add(
          new BuilderSite.Placed(
              integer(fields.get(0)),
              integer(fields.get(1)),
              integer(fields.get(2)),
              text(fields.get(3)),
              properties,
              payload));
    }
    return blocks;
  }

  /// The snapshot that holds the case's blocks in air, or none when the case's world is null. It
  /// covers whole sections around the blocks and the chunk at the origin, in the dimension that
  /// `snapshot` names.
  private static CapturedWorld world(Map<String, JsonValue> row) {
    JsonValue raw = row.get("world");
    if (raw == JsonNull.NULL) {
      return Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    }
    var blocks = blocks(raw);
    OptionalLong lowest = blocks.stream().mapToLong(BuilderSite.Placed::y).min();
    long floor = Math.floorDiv(Math.min(lowest.orElse(64), 64), 16) * 16;
    String dimension = text(row.getOrDefault("snapshot", new JsonString(OVERWORLD)));
    byte[] bytes = BuilderSite.SnapshotBytes.of(dimension, floor, 96, blocks);
    String path = ".ae/snapshots/" + Fingerprint.of(bytes).digits() + ".json";
    return Engine.capturedWorld(
            new EditorResult.WorldSelection.Selected(
                path, Map.of(path, new EditorResult.Source(bytes))))
        .orElseThrow();
  }

  private static WorkerProblem problem(
      Path site, EditorResult.SolvedBinding captured, String target, CapturedWorld world)
      throws IOException {
    // Hand-built legacy histories have no world headers and use local identities throughout.
    var layout = Files.exists(site.resolve("world.ae")) ? WorldLayout.open(site) : null;
    var headers = new LinkedHashMap<String, EditorResult.Source>();
    if (layout != null) {
      for (String path : List.of("world.ae", layout.assembly() + "/assembly.ae")) {
        headers.put(path, new EditorResult.Source(Files.readAllBytes(site.resolve(path))));
      }
    }
    // The worker receives full identities for elements and digests, but member references
    // and kinds stay local to the assembly.
    var elements = new ArrayList<EditorResult.Element>();
    var files = new LinkedHashMap<String, Map<String, String>>();
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    for (var element : captured.elements()) {
      String name = layout == null ? element.name() : layout.scope().qualify(element.name());
      elements.add(element(name, element.kind(), element.component(), element.members()));
      files.put(name, Map.of());
      sources.put(name, new EditorResult.Source(new byte[32]));
    }
    String identity = layout == null ? target : layout.scope().qualify(target);
    var current =
        elements.stream()
            .filter(element -> element.name().equals(identity))
            .findFirst()
            .orElseThrow();
    var authoring =
        new EditorResult.AuthoringCapture(
            Map.of(), files, sources, sources, Optional.of(captured.constraints()));
    var load =
        new EditorResult.RegisteredLoad(
            Map.of(COMPONENT, "sha256:" + "0".repeat(64)), List.of(COMPONENT), Optional.empty());
    var facts =
        new ToolBinding.Facts(
            elements, List.of(), Optional.of(List.of()), Optional.of(load), Optional.of(authoring));
    var binding =
        new ToolBinding(
            "fixture",
            Optional.empty(),
            Map.of(),
            headers,
            Optional.of(captured.metadata()),
            facts,
            true);
    var problem =
        WorkerProblem.create(binding, current, world, (removed, _) -> List.copyOf(removed))
            .orElseThrow();
    problem.captureStore(site, COMPONENT, Map.of());
    return problem;
  }

  /// The binding of a design: `design` gives each extension element the elements it reads a digest
  /// of, `plain` the elements it only names, and `kernel` the elements of the kernel. `overrides`
  /// gives the design that replaces the case's own.
  private static EditorResult.SolvedBinding binding(
      Map<String, JsonValue> row, Map<String, JsonValue> overrides) {
    var design = object(overrides.getOrDefault("design", row.get("design")));
    var plain = object(overrides.getOrDefault("plain", new JsonObject(Map.of())));
    var elements = new ArrayList<EditorResult.Element>();
    var kinds = new ArrayList<EditorResult.Kind>();
    design.forEach((name, references) -> {
      var members = new LinkedHashMap<String, EditorResult.Value>();
      var types = new LinkedHashMap<String, String>();
      var reads = new ArrayList<EditorResult.KindRead>();
      members.put("reads", new EditorResult.Value(references, AT, AT));
      types.put("reads", "ELEMENTS");
      reads.add(new EditorResult.KindRead("reads", EditorResult.ReadKind.DIGEST, ""));
      if (plain.containsKey(name)) {
        members.put("near", new EditorResult.Value(plain.get(name), AT, AT));
        types.put("near", "ELEMENTS");
      }
      elements.add(element(name, name, COMPONENT, members));
      kinds.add(
          new EditorResult.Kind(
              COMPONENT,
              name,
              types,
              List.of(),
              reads,
              Optional.empty(),
              Set.of(),
              Map.of(),
              Map.of(),
              Optional.empty(),
              Map.of()));
    });
    for (String name : names(overrides.getOrDefault("kernel", row.getOrDefault("kernel", EMPTY)))) {
      elements.add(element(name, name, "kernel", Map.of()));
    }

    var metadata = new EditorResult.Metadata(kinds, Map.of(), List.of());
    var box = new EditorResult.Box(-64, -64, -64, 64, 128, 64);
    var constraints = new EditorResult.SiteConstraints(box, Map.of());
    return new EditorResult.SolvedBinding(metadata, List.of(), constraints, elements, List.of());
  }

  private static EditorResult.Element element(
      String name, String kind, String component, Map<String, EditorResult.Value> members) {
    return new EditorResult.Element(
        name, kind, component, AT, AT, AT, AT, Optional.empty(), Optional.empty(), members);
  }

  private static Position position(JsonValue raw) {
    var p = array(raw);
    return new Position(integer(p.get(0)), integer(p.get(1)), integer(p.get(2)));
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static List<String> names(JsonValue value) {
    return array(value).stream().map(SolverBuildersConformanceTest::text).toList();
  }

  private static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  private static Map<String, JsonValue> object(JsonValue value) {
    return ((JsonObject) value).members();
  }

  private static JsonValue parse(String line) {
    var result =
        (ReadResult.Accepted) CanonicalJson.readValue(line.getBytes(StandardCharsets.UTF_8));
    return result.value();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }
}
