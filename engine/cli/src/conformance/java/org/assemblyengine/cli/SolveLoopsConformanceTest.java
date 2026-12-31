package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs the loop and repeated pending cases on saved sites through the real solve entry points.
class SolveLoopsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path ROOT = StaleCase.ROOT.resolveSibling("solve-loops");
  private static final String COMPONENT = "test.loops";
  private static final String NODE =
      """
      kind node
      member value INTEGER required
      member on ELEMENT optional
      member links ELEMENTS optional
      member note ELEMENT optional
      read on digest
      read links digest
      solved answer
      """;
  @TempDir Path temp;

  /// Exercise each proposed graph. The preexisting loop runs in SolveStaleConformanceTest.
  @TestFactory
  Stream<DynamicTest> loops() throws IOException {
    return cases("loops")
        .filter(row -> !id(row).equals("existing"))
        .map(row -> dynamicTest(id(row), () -> checkLoop(row)));
  }

  /// The proposed-view case needs the neighboring changes at integration.
  @TestFactory
  Stream<DynamicTest> runs() throws IOException {
    return cases("runs")
        .filter(row -> !id(row).equals("move"))
        .flatMap(row -> {
          var changes = names(row.path("interventions"));
          if (changes.isEmpty()) changes = List.of("");
          return changes.stream()
              .map(change -> dynamicTest(id(row) + " " + change, () -> checkRuns(row, change)));
        });
  }

  /// One independent case per line.
  private static Stream<JsonNode> cases(String name) throws IOException {
    return Files.readAllLines(ROOT.resolve(name + ".jsonl")).stream().map(JSON::readTree);
  }

  /// The case name selects its setup.
  private static String id(JsonNode row) {
    return row.path("id").asString();
  }

  /// Ordered names, empty for an omitted list.
  private static List<String> names(JsonNode array) {
    return array.valueStream().map(JsonNode::asString).toList();
  }

  /// Member assignments in the fixture solver's control syntax.
  private static String members(JsonNode fields) {
    var values = new ArrayList<String>();
    fields
        .properties()
        .forEach(field -> {
          if (field.getKey().equals("kind")) return;
          var value = field.getValue();
          values.add(
              field.getKey()
                  + "="
                  + (value.isArray()
                      ? "[" + String.join(",", names(value)) + "]"
                      : value.asString()));
        });
    return String.join(" ", values);
  }

  /// Each invocation starts on its own saved site with the common stored world.
  private static Path install(Path site, JsonNode row) throws Exception {
    site = Files.createTempDirectory(site.getParent(), site.getFileName().toString());
    String kinds = NODE;
    if (id(row).equals("default"))
      kinds +=
          """
          kind pin
          member value INTEGER required
          member on ELEMENT optional default:b
          read on digest
          solved answer
          """;
    if (id(row).equals("partial")) kinds += "solved extra\n";
    StringBuilder design = new StringBuilder();
    if (row.has("site")) {
      row.path("site")
          .properties()
          .forEach(e ->
              design
                  .append(e.getValue().path("kind").asString("node"))
                  .append(" ")
                  .append(e.getKey())
                  .append(" { value = 0 ")
                  .append(members(e.getValue()))
                  .append(" }\n"));
    } else {
      design.append("node a { value = 0");
      if (!id(row).equals("independent") && !id(row).equals("partial")) design.append(" on = b");
      design.append(" }\n");
      if (!id(row).equals("partial")) design.append("node b { value = 0 }\n");
    }
    StaleCase.install(
        site,
        kinds + "designs\n",
        design.toString(),
        Map.of(
            COMPONENT,
            List.of(id(row).equals("default") ? "solver lay node pin" : "solver lay node")),
        true,
        List.of(),
        Map.of(),
        COMPONENT);
    Files.createDirectories(site.resolve(StaleCase.CONTROL));
    return site;
  }

  /// Tell each solver which edits and store writes to propose.
  private static void controls(Path site, JsonNode row) throws IOException {
    var control = site.resolve(StaleCase.CONTROL);
    String target = row.path("target").asString();
    for (String name : names(row.path("starts"))) {
      var lines = new ArrayList<String>();
      var edit = row.path("edits").path(name);
      if (edit.isObject()) {
        lines.add("members " + members(edit));
        lines.add("digest-with");
      }
      if (name.equals(target))
        row.path("adds")
            .properties()
            .forEach(e ->
                lines.add(
                    "new test.loops node " + e.getKey() + " value=0 " + members(e.getValue())));
      Files.write(control.resolve("edits." + name), lines);
    }
    if (row.has("store")) {
      var note = site.resolve("bay/data/stores/test.loops/note");
      Files.createDirectories(note.getParent());
      Files.writeString(note, "old");
      for (String name : names(row.path("starts")))
        Files.writeString(control.resolve("stages." + name), "note");
    }
  }

  /// Select the exact stored files for a standalone or served job.
  private static List<String> stored(Path site) throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot",
        inputs.snapshot().orElseThrow().digits(),
        "--registry",
        inputs.registry().orElseThrow().digits());
  }

  /// Run the CLI and validate every event against the unchanged schema.
  private static List<JsonNode> command(Path site, String target, int status) throws Exception {
    var args = new ArrayList<>(List.of("--json", "solve", "--assembly", "bay"));
    if (target.isEmpty()) args.add("--stale");
    else args.addAll(List.of(target, "--component", COMPONENT, "--solver", "lay"));
    args.addAll(stored(site));
    var run = CaseFiles.run(args, site);
    assertEquals(status, run.status(), run.printed());
    assertEquals("", run.err());
    var schema = SolveConformanceTest.eventsSchema();
    var events = run.out().lines().map(JSON::readTree).toList();
    for (var event : events) assertTrue(schema.validate(event).isEmpty(), event::toString);
    return events;
  }

  /// The jobs actually started, in order.
  private static List<String> starts(List<JsonNode> events) {
    return events.stream()
        .filter(e -> e.path("event").asString().equals("job"))
        .map(e -> SolveStaleConformanceTest.local(e.path("element").asString()))
        .toList();
  }

  /// Apply the whole review with the independent client.
  private static void accept(Path site, JsonNode terminal) throws IOException {
    var offers = terminal.path("review").valueStream().map(WorldSolverFixture::offer).toList();
    if (offers.isEmpty()) return;
    var review = StaleAcceptance.WorldReview.read(site, offers);
    assertTrue(review.check().isEmpty());
    review.commit();
  }

  /// All files a solve must leave untouched before acceptance.
  private static Map<String, String> authored(Path site) throws IOException {
    var files = new TreeMap<>(SolveStaleConformanceTest.entries(site));
    files.keySet().removeIf(path -> path.startsWith(".ae") && !path.equals(StaleBindings.TABLE));
    return files;
  }

  /// Check the same proposed loop on the applicable single and batch paths.
  private void checkLoop(JsonNode row) throws Exception {
    String target = row.path("target").asString();
    boolean failed = row.path("result").asString().equals("failed");
    var site = install(temp.resolve("batch"), row);
    boolean current = id(row).equals("current");
    if (current) accept(site, command(site, "", 0).getLast());
    controls(site, row);
    var before = authored(site);
    var events = command(site, current ? target : "", failed ? 1 : 0);
    var terminal = events.getLast();
    if (!current) assertEquals(names(row.path("starts")), starts(events));
    assertEquals(before, authored(site));
    if (!failed) {
      assertFalse(terminal.has("pending"));
      accept(site, terminal);
      if (id(row).equals("no-addition"))
        assertFalse(Files.readString(site.resolve("bay/design.ae")).contains("on = b"));
      return;
    }
    assertEquals("solver_failed", terminal.path("findings").path(0).path("cause").asString());
    checkFailure(row, terminal.path("result"));
    if (!current) {
      Path jobs = site.resolve(".ae-world/jobs");
      for (var event : events) {
        if (!event.path("event").asString().equals("job")) continue;
        var directory = jobs.resolve(event.path("job").asString());
        if (!event.path("element").asString().equals("bay." + target))
          assertFalse(Files.exists(directory));
        else {
          assertFalse(Files.exists(directory.resolve("solution")));
          assertFalse(Files.exists(directory.resolve("store")));
          assertFalse(Files.exists(directory.resolve("review.json")));
        }
      }
    }
    if (!current) checkTextFailure(row, install(temp.resolve("text"), row));
    if (id(row).equals("staged")) return;
    if (!current) {
      var single = install(temp.resolve("single"), row);
      controls(single, row);
      checkFailure(row, command(single, target, 1).getLast().path("result"));
    }
    var served = install(temp.resolve("served"), row);
    if (current) accept(served, command(served, "", 0).getLast());
    controls(served, row);
    checkServed(row, served, target);
  }

  /// The complete ordered groups, excluding any element that only reaches one.
  private static String reason(JsonNode row) {
    return String.join(
        " and ",
        row.path("loops")
            .valueStream()
            .map(loop -> "digest loop among " + String.join(", ", names(loop)))
            .toList());
  }

  /// A failed job gives its reason and no edit.
  private static void checkFailure(JsonNode row, JsonNode result) {
    assertEquals("failed", result.path("outcome").asString());
    assertTrue(result.path("edit").isNull());
    assertTrue(
        result.path("report").path("summary").asString().endsWith(reason(row)), result::toString);
  }

  /// The batch's text must name the loop beyond the job named by AE8026.
  private static void checkTextFailure(JsonNode row, Path site) throws Exception {
    controls(site, row);
    var run = StaleRun.run(site, Rendering.TEXT, StaleRun.Interruption.NONE);
    assertEquals(1, run.exit().status());
    assertTrue(run.out().contains(reason(row)), run.out());
  }

  /// Solve the same target through the packaged server.
  private void checkServed(JsonNode row, Path site, String target) throws Exception {
    try (var session =
        PendingSolveSession.start(
            site, stored(site), site.resolveSibling(site.getFileName() + ".err"))) {
      session.status();
      var start = JSON.createObjectNode().put("component", COMPONENT).put("solver", "lay");
      var lines = Files.readAllLines(site.resolve("bay/design.ae"));
      int index = 0;
      while (!lines.get(index).startsWith("node " + target + " ")) index++;
      start
          .putObject("target")
          .put("path", "bay/design.ae")
          .putObject("start")
          .put("line", index)
          .put("character", 0);
      String directory = session.request("ae/job/start", start).path("directory").asString();
      var request = JSON.createObjectNode().put("job", Path.of(directory).getFileName().toString());
      checkFailure(row, session.request("ae/job/result", request));
      session.shutdown();
    }
  }

  /// Compare text and JSON runs on separate sites, with the same decisions between runs.
  private void checkRuns(JsonNode row, String change) throws Exception {
    var site = install(temp.resolve("json"), row);
    var text = install(temp.resolve("text"), row);
    var sentinels = new TreeMap<Path, byte[]>();
    if (id(row).equals("partial")) {
      for (Path root : List.of(site, text)) {
        Files.writeString(root.resolve(StaleCase.CONTROL).resolve("gives.a"), "answer");
        accept(root, command(root, "", 0).getLast());
        Files.deleteIfExists(root.resolve(".ae-world/jobs/last-stale.json"));
      }
    }
    for (int pass = 0; pass < row.path("runs").size(); pass++) {
      var expected = row.path("runs").path(pass);
      for (Path root : List.of(site, text)) {
        if (pass == 1) intervene(root, row, change, sentinels);
        configure(root, row, pass);
      }
      var events = runPass(site, row, pass);
      var terminal = events.getLast();
      assertEquals(names(expected.path("starts")), starts(events));
      assertEquals(
          names(expected.path("pending")),
          names(terminal.path("pending")).stream().map(SolveStaleConformanceTest::local).toList());
      checkBytes(site, terminal, expected, starts(events));
      var run = textPass(text, row, pass);
      assertEquals(0, run.exit().status(), run.out());
      checkText(expected, run.out());
      if (expected.path("pending").isEmpty())
        assertFalse(Files.exists(site.resolve(".ae-world/jobs/last-stale.json")));
      if (pass > 0 || !row.path("discard").asBoolean()) {
        accept(site, terminal);
        accept(text, terminalFor(text, run.out()));
      }
    }
    for (var sentinel : sentinels.entrySet()) {
      assertArrayEquals(sentinel.getValue(), Files.readAllBytes(sentinel.getKey()));
    }
  }

  /// An intervening edit refuses the whole world review and leaves the previous evidence intact.
  @Test
  void preservesEvidenceWhenAReviewContainsARefusedOffer() throws Exception {
    var row = cases("runs").filter(r -> id(r).equals("repeat")).findFirst().orElseThrow();
    Path site = install(temp.resolve("held"), row);
    configure(site, row, 0);
    accept(site, command(site, "", 0).getLast());
    Path record = site.resolve(".ae-world/jobs/last-stale.json");
    var before = Files.readAllBytes(record);
    configure(site, row, 1);
    Path control = site.resolve(StaleCase.CONTROL);
    Files.writeString(
        control.resolve("edits.b"), "hold\n", java.nio.file.StandardOpenOption.APPEND);
    var run =
        CompletableFuture.supplyAsync(() -> {
          try {
            return StaleRun.run(site, Rendering.TEXT, StaleRun.Interruption.NONE);
          } catch (Exception failure) {
            throw new java.util.concurrent.CompletionException(failure);
          }
        });
    try {
      Path holding = control.resolve("holding");
      for (int attempt = 0; attempt < 6000 && !Files.exists(holding) && !run.isDone(); attempt++)
        Thread.sleep(10);
      assertTrue(Files.exists(holding));
      Files.writeString(
          site.resolve("bay/design.ae"), "\n# changed\n", java.nio.file.StandardOpenOption.APPEND);
    } finally {
      Files.createFile(control.resolve("release"));
    }
    var finished = run.get();
    assertEquals(1, finished.exit().status(), finished.out());
    assertFalse(finished.out().contains("The world does not settle."), finished.out());
    assertTrue(finished.out().contains("AE8026"), finished.out());
    assertTrue(Files.readString(site.resolve("bay/design.ae")).endsWith("# changed\n"));
    assertArrayEquals(before, Files.readAllBytes(record));
  }

  /// A failed or interrupted attempt leaves the last completed review available. The two jobs stage
  /// the same store path, so the projected store must use the last write.
  @Test
  void comparesTheLastCompletedReviewAcrossFailedAttempts() throws Exception {
    var row = cases("runs").filter(r -> id(r).equals("repeat")).findFirst().orElseThrow();
    Path site = install(temp.resolve("stored"), row);
    Path control = site.resolve(StaleCase.CONTROL);
    for (String name : List.of("a", "b"))
      Files.writeString(control.resolve("stages." + name), "note");
    configure(site, row, 0);
    accept(site, command(site, "", 0).getLast());
    assertEquals("a", Files.readString(site.resolve("bay/data/stores/test.loops/note")));
    Path record = site.resolve(".ae-world/jobs/last-stale.json");
    String before = Files.readString(record);
    configure(site, row, 1);
    Files.writeString(control.resolve("outcome.a"), "failed");
    command(site, "", 1);
    assertEquals(before, Files.readString(record));
    Files.delete(control.resolve("outcome.a"));
    var interrupted = StaleRun.run(site, Rendering.TEXT, new StaleRun.Interruption(true, 0, false));
    assertEquals(1, interrupted.exit().status());
    assertEquals(before, Files.readString(record));
    var repeated = StaleRun.run(site, Rendering.TEXT, StaleRun.Interruption.NONE);
    checkText(row.path("runs").path(1), repeated.out());
  }

  /// Hold a lower numbered ledger during the first run only.
  private static List<JsonNode> runPass(Path site, JsonNode row, int pass) throws Exception {
    if (pass != 0 || !id(row).equals("reused-number")) return command(site, "", 0);
    try (var ledger = WorldSolverFixture.jobs(site).ledger()) {
      assertEquals(1, ledger.number());
      return command(site, "", 0);
    }
  }

  /// The text path must also compare across a reused ledger number.
  private static StaleRun.Result textPass(Path site, JsonNode row, int pass) throws Exception {
    if (pass != 0 || !id(row).equals("reused-number"))
      return StaleRun.run(site, Rendering.TEXT, StaleRun.Interruption.NONE);
    try (var ledger = WorldSolverFixture.jobs(site).ledger()) {
      assertEquals(1, ledger.number());
      return StaleRun.run(site, Rendering.TEXT, StaleRun.Interruption.NONE);
    }
  }

  /// Read the review through the paths the text run gives the user.
  private static JsonNode terminalFor(Path site, String output) throws IOException {
    var result = JSON.createObjectNode();
    var review = result.putArray("review");
    for (String line : output.lines().filter(s -> s.startsWith("solved: ")).toList()) {
      review.add(
          JSON.readTree(
              Files.readString(site.resolve(line.substring(line.indexOf(".ae-world/jobs/"))))));
    }
    return result;
  }

  /// Alternate the proposed values or leave the second pass without edits.
  private static void configure(Path root, JsonNode row, int pass) throws IOException {
    if (id(row).equals("partial")) return;
    int value = pass == 0 || row.path("discard").asBoolean() ? 1 : 0;
    for (String name : List.of("a", "b")) {
      var edits = new ArrayList<>(List.of("peers"));
      if (pass == 0 || !id(row).equals("once")) {
        edits.add("members value=" + value);
        edits.add("digest-with");
      }
      Files.write(root.resolve(StaleCase.CONTROL).resolve("edits." + name), edits);
    }
  }

  /// Only a repeated projection replaces the ordinary invitation.
  private static void checkText(JsonNode expected, String output) {
    var pending =
        String.join(
            ", ", names(expected.path("pending")).stream().map(name -> "bay." + name).toList());
    switch (expected.path("text").asString()) {
      case "repeat" -> {
        assertTrue(
            output.endsWith(
                "The world does not settle. The pending list is still " + pending + ".\n"),
            output);
        assertFalse(output.contains("again once"));
      }
      case "pending" -> assertTrue(output.contains("pending: " + pending + "; run"), output);
      case "clear" -> assertFalse(output.contains("pending"), output);
      default -> throw new AssertionError(expected);
    }
  }

  /// Count payload and whole-envelope equality against the files before acceptance.
  private static void checkBytes(
      Path site, JsonNode terminal, JsonNode expected, List<String> starts) throws IOException {
    var files = new ArrayList<String>();
    var payloads = new ArrayList<String>();
    for (int i = 0; i < starts.size(); i++) {
      var change = terminal.path("review").path(i).path("edit").path("documentChanges").path(0);
      Path old = site.resolve("bay/data/solved/" + starts.get(i) + ".answer");
      if (!Files.exists(old)) continue;
      var before = Files.readAllBytes(old);
      var after = Files.readAllBytes(Path.of(URI.create(change.path("oldUri").asString())));
      if (java.util.Arrays.equals(before, after)) files.add(starts.get(i));
      if (Engine.solvedPayload(before, "answer").equals(Engine.solvedPayload(after, "answer")))
        payloads.add(starts.get(i));
    }
    assertEquals(names(expected.path("samePayload")), payloads);
    assertEquals(names(expected.path("sameFiles")), files);
  }

  /// Alter one input or one piece of retained evidence between passes.
  private static void intervene(Path root, JsonNode row, String change, Map<Path, byte[]> sentinels)
      throws IOException {
    Path jobs = root.resolve(".ae-world/jobs");
    Path marker = jobs.resolve("last-stale.json");
    if (id(row).equals("legacy")) Files.delete(marker);
    if (id(row).equals("unwritable")) {
      Files.deleteIfExists(marker);
      Files.createDirectory(marker);
    }
    if (change.isEmpty()) return;
    var ids = names(JSON.readTree(Files.readString(marker)).path("jobs"));
    Path first = jobs.resolve(ids.getFirst());
    Path result = first.resolve("result.json");
    switch (change) {
      case "append a design comment" ->
          Files.writeString(
              root.resolve("bay/design.ae"),
              "\n# changed\n",
              java.nio.file.StandardOpenOption.APPEND);
      case "add a store file" -> {
        var note = root.resolve("bay/data/stores/test.loops/note");
        Files.createDirectories(note.getParent());
        Files.writeString(note, "extra");
      }
      case "select another valid snapshot" -> replaceSnapshot(root);
      case "select another valid registry" -> replaceRegistry(root);
      case "truncate last-stale.json" -> Files.writeString(marker, "{");
      case "change a retained result" ->
          Files.writeString(result, Files.readString(result).replace("laid", "changed"));
      case "remove one review.json" -> Files.delete(first.resolve("review.json"));
      case "reverse the recorded job order" ->
          Files.writeString(
              marker,
              Files.readString(marker)
                  .replace(ids.getFirst(), "temporary")
                  .replace(ids.getLast(), ids.getFirst())
                  .replace("temporary", ids.getLast()));
      case "replace the record with a link" -> link(root, marker, sentinels);
      case "replace a retained result with a link" -> link(root, result, sentinels);
      default -> throw new AssertionError(change);
    }
  }

  /// A link points at the exact bytes so that following it would give a false warning.
  private static void link(Path root, Path file, Map<Path, byte[]> sentinels) throws IOException {
    Path sentinel = root.resolveSibling(root.getFileName() + ".sentinel");
    sentinels.put(sentinel, Files.readAllBytes(file));
    Files.move(file, sentinel);
    Files.createSymbolicLink(file, sentinel);
  }

  /// Keep the same world with a different stored tick.
  private static void replaceSnapshot(Path site) throws IOException {
    Path dir = site.resolve(".ae-world/snapshots");
    try (var files = Files.list(dir)) {
      var path = files.findFirst().orElseThrow();
      byte[] bytes =
          Files.readString(path)
              .replace("1200", "1201")
              .getBytes(java.nio.charset.StandardCharsets.UTF_8);
      Files.delete(path);
      Files.write(dir.resolve(Fingerprint.of(bytes).digits() + ".json"), bytes);
    }
  }

  /// Select the other stored registry used by the stale solve fixtures.
  private static void replaceRegistry(Path site) throws IOException {
    Path dir = site.resolve(".ae-world/registry");
    Files.delete(dir.resolve(PendingSolveSite.REGISTRY + ".json"));
    Path source = ROOT.resolveSibling("plan-directory/lever-on-wall/.ae/registry");
    try (var files = Files.list(source)) {
      Path path = files.findFirst().orElseThrow();
      Files.copy(path, dir.resolve(path.getFileName()));
    }
  }
}
