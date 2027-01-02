package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs the command against real children with the same paths and the same component bytes.
class WorkerSessionConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path CASES = PendingSolveSite.FIXTURES.resolve("solve-workers/cases.txt");

  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> sequences() throws IOException {
    return Files.readAllLines(CASES).stream()
        .map(line -> line.split("\\|", -1))
        .map(row -> dynamicTest(row[0], () -> check(row)));
  }

  /// A worker that exhausts its heap leaves the accepted solution and its binding intact.
  @Test
  void outOfMemoryLeavesTheAcceptedSolutionInPlace() throws IOException {
    var site = WorkerReuseConformanceTest.install(temp.resolve("saved"), "one");
    var children = new Children();
    try (var workers = new StandaloneWorkers(children, StandaloneWorkers.Retention.COMMAND)) {
      var success = execute(site, "one", workers, children);
      assertEquals(0, success.status(), success::printed);
      var offer = JSON.readTree(success.out().lines().toList().getLast()).path("result");
      WorldSolverFixture.accept(site, offer);
      var saved = site.resolve("bay/data/solved/a.answer");
      var table = site.resolve(StaleBindings.TABLE);
      byte[] solution = Files.readAllBytes(saved);
      byte[] binding = Files.readAllBytes(table);
      Files.writeString(site.resolve("bay/items.ae"), "item a { mode = 4 }\n");
      var failed = execute(site, "heap", workers, children);
      assertEquals(1, failed.status(), failed::printed);
      var terminal = JSON.readTree(failed.out().lines().toList().getLast());
      assertEquals("solver_failed", terminal.path("findings").path(0).path("cause").asString());
      assertEquals(
          "The solver ran out of memory. Use a snapshot of a smaller area.",
          terminal.path("result").path("report").path("summary").asString(),
          failed::printed);
      assertArrayEquals(solution, Files.readAllBytes(saved));
      assertArrayEquals(binding, Files.readAllBytes(table));
    }
  }

  /// The same paths let us compare the exact URIs and the bytes everywhere in the site.
  private void check(String[] row) throws IOException {
    var root = Files.createDirectory(temp.resolve(row[0]));
    var requests = List.of(row[1].split(","));
    var fresh = run(root, requests, StandaloneWorkers.Retention.COMMAND);
    CaseFiles.delete(root);
    Files.createDirectory(root);
    var shared = run(root, requests, StandaloneWorkers.Retention.SESSION);
    assertEquals(row[2], shared.numbers(), "worker identity");
    assertEquals(row[3], shared.statuses(), "command exits");
    assertEquals(row[4], shared.payloads(), "saved answers");
    assertEquals(fresh.entries().size(), shared.entries().size());
    for (int i = 0; i < fresh.entries().size(); i++) {
      var expected = fresh.entries().get(i);
      var actual = shared.entries().get(i);
      assertEquals(expected.events(), actual.events(), requests.get(i));
      CaseFiles.assertSameFiles(expected.files(), actual.files());
    }
    System.out.println(row[0] + " fresh " + fresh.numbers() + " shared " + shared.numbers());
  }

  /// A command's process number, complete output, files and decoded answer bytes.
  private record Observation(
      int worker, CaseFiles.Run events, Map<String, byte[]> files, String payloads) {}

  /// A site's runs in request order, projected to the fixture's last three columns.
  private record Sequence(List<Observation> entries) {
    String numbers() {
      return String.join(",", entries.stream().map(row -> Integer.toString(row.worker())).toList());
    }

    String statuses() {
      return String.join(
          ",", entries.stream().map(row -> Integer.toString(row.events().status())).toList());
    }

    String payloads() {
      return String.join(",", entries.stream().map(Observation::payloads).toList());
    }
  }

  /// Record actual child identities at the launcher, independently of command output.
  private static Sequence run(
      Path root, List<String> requests, StandaloneWorkers.Retention retention) throws IOException {
    var children = new Children();
    var entries = new ArrayList<Observation>();
    try (var workers = new StandaloneWorkers(children, retention)) {
      for (int i = 0; i < requests.size(); i++) {
        var request = requests.get(i);
        var site = WorkerReuseConformanceTest.install(root.resolve("site-" + i), request);
        int before = children.number();
        var result = execute(site, request, workers, children);
        int number = request.equals("empty") ? 0 : children.number();
        if (number == 0) assertEquals(before, children.number(), "empty run launched a worker");
        if (number != 0) {
          assertEquals(
              retention == StandaloneWorkers.Retention.SESSION && result.status() == 0,
              children.last().isAlive(),
              "child lifetime after " + request);
        }
        var files = CaseFiles.read(site);
        var payloads = inspect(site, request, result, files);
        entries.add(new Observation(number, result, files, payloads));
      }
    }
    children.started.forEach(child -> assertFalse(child.isAlive(), "leaked worker"));
    // The worker's launch directory is the first site. Check it again after every later
    // request, including failed and cancelled ones, has had a chance to write there.
    for (int i = 0; i < entries.size(); i++) {
      CaseFiles.assertSameFiles(entries.get(i).files(), CaseFiles.read(root.resolve("site-" + i)));
    }
    return new Sequence(entries);
  }

  /// Retarget the alias at the first event, before capture. Both paths must pin the site first.
  @Test
  void anAliasUsesTheSamePhysicalRootAsTheJobLedger() throws IOException {
    for (String request : List.of("one", "batch")) {
      var root = Files.createDirectory(temp.resolve(request));
      checkAlias(root, request);
    }
  }

  /// Different components distinguish the original capture from the replacement site's.
  private static void checkAlias(Path root, String request) throws IOException {
    var site = WorkerReuseConformanceTest.install(root.resolve("physical"), request);
    var other = WorkerReuseConformanceTest.install(root.resolve("other"), "two");
    var before = CaseFiles.read(other);
    var alias = Files.createSymbolicLink(root.resolve("alias"), site);
    var children = new Children();
    children.onStarted =
        () -> {
          try {
            Files.delete(alias);
            Files.createSymbolicLink(alias, other);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        };
    try (var workers = new StandaloneWorkers(children, StandaloneWorkers.Retention.SESSION)) {
      var result = execute(alias, request, workers, children);
      assertEquals(other, alias.toRealPath());
      CaseFiles.assertSameFiles(before, CaseFiles.read(other));
      assertEquals(0, result.status(), result.out());
      var terminal = JSON.readTree(result.out().lines().toList().getLast());
      var offer =
          terminal.has("review") ? terminal.path("review").path(0) : terminal.path("result");
      var file = offer.path("edit").path("documentChanges").path(0);
      assertEquals(
          site.resolve("bay/items.ae").toUri().toString(), file.path("designUri").asString());
      var id =
          Files.readString(site.resolve(".ae-world/jobs/serve-1"))
              .lines()
              .findFirst()
              .orElseThrow();
      assertEquals(id, offer.path("job").asString());
      assertTrue(
          Files.isRegularFile(site.resolve(".ae-world/jobs").resolve(id).resolve("solution")));
      assertEquals(
          request.equals("batch") ? "0101,0101,0101" : "0101",
          inspect(site, request, result, CaseFiles.read(site)));
    }
  }

  /// The second request cannot use a dead child or its closed pipe.
  @Test
  void aChildThatDiesBetweenRequestsIsReplacedBeforeDispatch() throws Exception {
    var children = new Children();
    try (var workers = new StandaloneWorkers(children, StandaloneWorkers.Retention.SESSION)) {
      for (String version : List.of("one", "two")) {
        var site = WorkerReuseConformanceTest.install(temp.resolve(version), version);
        var result = execute(site, version, workers, children);
        assertEquals(0, result.status(), result.out());
        assertEquals(
            version.equals("one") ? "0101" : "0201",
            inspect(site, version, result, CaseFiles.read(site)));
        if (version.equals("one")) {
          var idle = children.last();
          idle.toHandle().destroyForcibly();
          assertTrue(idle.waitFor(30, TimeUnit.SECONDS));
        }
      }
      assertEquals(2, children.number());
    }
    assertFalse(children.last().isAlive());
  }

  /// Both jobs finish in the child. Only the host sees the last proposal invalidate the first.
  @Test
  void aRefusedReviewDiscardsTheWorkerBeforeTheNextBatch() throws IOException {
    var expected = SolveGuardConformanceTest.row("worker-after-refusal");
    var rejected = temp.resolve("collision");
    LinkSite.layWorld(rejected, "line main { mode = assert }\nline z { mode = duplicate }\n", "");
    var next = temp.resolve("next");
    LinkSite.layWorld(next, "line alpha {}\n", "");
    var children = new Children();
    try (var workers = new StandaloneWorkers(children, StandaloneWorkers.Retention.SESSION)) {
      var refusal = execute(rejected, "batch", workers, children);
      assertEquals(expected.path("exits").get(0).asInt(), refusal.status(), refusal.out());
      assertTrue(refusal.out().contains("main"), refusal.out());
      assertEquals(expected.path("workers").get(0).asInt(), children.number());
      assertFalse(children.last().isAlive());
      var success = execute(next, "batch", workers, children);
      assertEquals(expected.path("exits").get(1).asInt(), success.status(), success.out());
      assertEquals(expected.path("workers").get(1).asInt(), children.number());
      assertTrue(children.last().isAlive());
    }
    assertFalse(children.last().isAlive());
  }

  /// Give a fresh standalone command the same interruption as a cancellation in a batch.
  static CaseFiles.Run interruptedSolve(Path site, String mode) throws IOException {
    var children = new Children();
    try (var workers = new StandaloneWorkers(children, StandaloneWorkers.Retention.COMMAND)) {
      return execute(site, mode, workers, children);
    }
  }

  private static CaseFiles.Run execute(
      Path site, String request, StandaloneWorkers workers, Children children) throws IOException {
    var inputs = StaleRun.inputs(site);
    var command = new SolveCommand(children);
    command.snapshot = inputs.snapshot().orElseThrow();
    command.registry = inputs.registry().orElseThrow();
    command.stale = request.startsWith("batch") || request.equals("empty");
    command.assembly = "bay";
    if (!command.stale) {
      command.element = "a";
      command.component = "fixture.reuse";
      command.solver = "check";
    }
    children.request = request;
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new Control(out, request, children),
            new PrintStream(err));
    var exit = command.run(site, events, workers);
    return new CaseFiles.Run(
        exit.status(), out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  /// All progress and terminal events are checked before comparison with the fresh process.
  private static String inspect(
      Path site, String request, CaseFiles.Run result, Map<String, byte[]> files)
      throws IOException {
    var events = result.out().lines().map(JSON::readTree).toList();
    assertEquals("", result.err());
    var progress =
        events.stream()
            .filter(event -> event.path("event").asString().equals("progress"))
            .map(event -> event.path("done").asInt())
            .toList();
    assertEquals(
        switch (request) {
          case "empty" -> List.of();
          case "batch" -> List.of(1, 1, 1);
          case "batch-failed", "batch-crash" -> List.of(1, 1);
          default -> List.of(1);
        },
        progress,
        result.out());
    var terminal = events.getLast();
    if (result.status() != 0) {
      checkFailure(request, terminal, files);
      return "-";
    }
    assertEquals("finished", terminal.path("event").asString());
    var offers = new ArrayList<JsonNode>();
    if (terminal.has("review")) terminal.path("review").forEach(offers::add);
    else offers.add(terminal.path("result"));
    if (offers.isEmpty()) return "-";
    var bytes = new ArrayList<String>();
    for (var offer : offers) {
      var folder = ".ae-world/jobs/" + offer.path("job").asString() + "/";
      assertEquals("Previous null", offer.path("report").path("summary").asString());
      var log = new String(files.get(folder + "worker.log"), StandardCharsets.UTF_8);
      checkLog(site, request, log);
      var payload = Engine.solvedPayload(files.get(folder + "solution"), "answer");
      var answer = new byte[payload.remaining()];
      payload.get(answer);
      bytes.add(HexFormat.of().formatHex(answer));
    }
    return String.join(",", bytes);
  }

  /// Compare the full observed settings with the fresh worker in the sequence comparison.
  private static void checkLog(Path site, String request, String log) {
    var expected = "joined 1\ndirect 1\n";
    if (request.equals("two")) expected += "registered " + site + "\nsolved " + site + "\n";
    if (request.equals("observed")) assertTrue(log.startsWith(expected + "settings "), log);
    else assertEquals(expected, log);
  }

  /// A reported failure keeps its own result. A dead or cancelled child leaves no job.
  private static void checkFailure(String request, JsonNode terminal, Map<String, byte[]> files) {
    var jobs = files.keySet().stream().filter(path -> path.startsWith(".ae-world/jobs/")).toList();
    var fault = terminal.path("fault");
    switch (request) {
      case "timeout" -> {
        assertEquals("cancel_timeout", fault.path("invariant").asString());
        assertEquals("worker did not end after cancellation", fault.path("message").asString());
      }
      case "crash", "batch-crash" -> {
        assertEquals("worker_fault", fault.path("invariant").asString());
        assertEquals("worker ended without a result", fault.path("message").asString());
      }
      case "cancelled" ->
          assertEquals("cancelled", terminal.path("findings").path(0).path("cause").asString());
      case "failed", "batch-failed", "heap" -> {
        assertEquals("solver_failed", terminal.path("findings").path(0).path("cause").asString());
        var result = terminal.path("result");
        assertEquals("failed", result.path("outcome").asString());
        var message = result.path("report").path("summary").asString();
        var expected =
            request.equals("heap")
                ? "The solver ran out of memory. Use a snapshot of a smaller area."
                : "fixture failure";
        assertTrue(message.contains(expected), message);
        var folder = ".ae-world/jobs/" + result.path("job").asString() + "/";
        assertEquals(
            List.of(folder + "result.json", folder + "worker.log", ".ae-world/jobs/serve-1"), jobs);
        return;
      }
      default -> throw new AssertionError(terminal);
    }
    assertEquals(List.of(), jobs);
  }

  /// Only the heap fixture uses a small heap. The other children use the installed launcher.
  private static final class Children implements SolveCommand.ChildStart {
    private final List<Process> started = new ArrayList<>();
    private String request = "";
    private Runnable onStarted = () -> {};

    @Override
    public Process start(Path root, EditorInputs inputs) throws IOException {
      var process =
          request.equals("heap")
              ? limited(root)
              : new ChildLauncher(root, inputs).startStandalone();
      started.add(process);
      return process;
    }

    private static Process limited(Path root) throws IOException {
      var java = Path.of(System.getProperty("java.home"), "bin", "java");
      return new ProcessBuilder(
              java.toString(),
              "-Xmx64m",
              "--add-modules",
              "ALL-DEFAULT",
              "--enable-native-access=ALL-UNNAMED",
              "-cp",
              System.getProperty("java.class.path"),
              ServeChild.class.getName(),
              "standalone")
          .directory(root.toFile())
          .redirectError(ProcessBuilder.Redirect.DISCARD)
          .start();
    }

    int number() {
      return started.size();
    }

    Process last() {
      return started.getLast();
    }
  }

  /// Deliver a signal only after the real child reaches the chosen solve.
  private static final class Control extends PrintStream {
    private final String request;
    private final Children children;
    private int progress;

    Control(ByteArrayOutputStream out, String request, Children children) {
      super(out, false, StandardCharsets.UTF_8);
      this.request = request;
      this.children = children;
    }

    @Override
    public void write(byte[] bytes, int offset, int length) {
      super.write(bytes, offset, length);
      var line = new String(bytes, offset, length, StandardCharsets.UTF_8);
      if (line.contains("\"event\":\"started\"")) children.onStarted.run();
      if (!line.contains("\"event\":\"progress\"")) return;
      progress++;
      if (request.equals("cancelled") || request.equals("timeout"))
        Thread.currentThread().interrupt();
      if (request.equals("crash") || (request.equals("batch-crash") && progress == 2))
        children.last().toHandle().destroyForcibly();
    }
  }
}
