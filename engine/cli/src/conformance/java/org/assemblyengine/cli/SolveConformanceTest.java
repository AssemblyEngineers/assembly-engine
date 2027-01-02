package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercises the independent command-line examples against the command.
class SolveConformanceTest {
  private static final Path FIXTURE = Path.of(System.getProperty("assembly.fixtureRoot"), "solve");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final String INVALID_SERVERS = "invalid server configuration";
  private static final String CHANGED_SITE = "invalid changed site";
  @TempDir Path site;

  /// Selects which stored world inputs the case installs.
  enum StoredFiles {
    SNAPSHOT_ONLY,
    WITH_REGISTRY,
    WITH_REGISTRY_REVERSED
  }

  @TestFactory
  Stream<DynamicTest> rejectedUsage() throws IOException {
    return Files.readAllLines(FIXTURE.resolve("usage.txt")).stream()
        .map(line -> line.split("\\|", -1))
        .filter(fields -> !fields[1].equals("accepted"))
        .map(fields -> dynamicTest(fields[0], () -> usage(fields)));
  }

  private void usage(String[] fields) throws IOException {
    var args = new ArrayList<>(List.of("solve"));
    if (fields[0].startsWith("--component,")) args.addAll(List.of("--assembly", "bay"));
    if (fields[0].startsWith("route3,")) args.addAll(List.of("--assembly", "bay"));
    if (!fields[0].equals("-")) args.addAll(List.of(fields[0].split(",")));
    var run = CaseFiles.run(args, site);
    args.addFirst("--json");
    var canonical = CaseFiles.run(args, site);
    assertEquals(2, run.status());
    assertEquals("", run.out());
    assertTrue(run.err().startsWith("error[AE1003]: "), run.err());
    assertTrue(canonical.err().contains("AE1003 " + fields[1] + ":"), canonical.err());
    try (var entries = Files.list(site)) {
      assertEquals(0, entries.count());
    }
  }

  @Test
  void stoppedTextMatchesFixture() throws IOException {
    var line = Files.readString(FIXTURE.resolve("stopped.json")).strip();
    var read = CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
    var event = (JsonObject) ((ReadResult.Accepted) read).value();
    var result = (JsonObject) event.members().get("result");
    var finding = new Finding.Named(Code.SOLVE, Cause.STOPPED, Place.NONE, "route3");
    var out = new ByteArrayOutputStream();
    var sink =
        new EventSink(
            Rendering.TEXT,
            InputStream.nullInputStream(),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(OutputStream.nullOutputStream()));
    sink.emit(new Event.SolveRefused(List.of(finding), Optional.of(result)));
    assertEquals(
        Files.readString(FIXTURE.resolve("stopped-human.txt"))
            .replace(".ae/jobs/", ".ae-world/jobs/"),
        out.toString(StandardCharsets.UTF_8));
  }

  @Test
  void helpMatchesFixture() throws IOException {
    var run = CaseFiles.run(List.of("solve", "--help"), site);
    assertEquals(0, run.status());
    assertEquals(Files.readString(FIXTURE.resolve("help.txt")), run.out());
    assertEquals("", run.err());
  }

  @Test
  void humanOutputPrintsTheSavedResultAndFindingWithoutProgress() throws Exception {
    install(site, WorkerListFixtures.Variant.SOLVE);
    markers(site, "solve-progress");
    var run =
        CaseFiles.run(
            List.of("solve", "bay.track", "--component", "fixture.transport", "--solver", "route"),
            site);
    assertEquals(1, run.status());
    assertEquals("", run.err());
    var lines = run.out().lines().toList();
    assertTrue(lines.getFirst().startsWith("result: "));
    assertEquals(
        "error[AE8026]: The solve for bay.track cannot finish: the solver stopped.", lines.get(1));
    String result = lines.getFirst().substring("result: ".length());
    String job = JSON.readTree(result).path("job").stringValue();
    String kept = ".ae-world/jobs/" + job + "/result.json";
    assertEquals("stopped: bay.track, job " + job + ", result in " + kept, lines.get(3));
    String summary = JSON.readTree(result).path("report").path("summary").stringValue();
    assertEquals("  " + summary, lines.get(4));
    assertTrue(Files.exists(site.resolve(kept)));
    assertEquals(
        result + "\n",
        Files.readString(site.resolve(".ae-world/jobs").resolve(job).resolve("result.json")));
  }

  /// Loads the contract schema from the same registered address as the fixture checker.
  static com.networknt.schema.Schema eventsSchema() throws IOException {
    return schema("solve-events.schema.json");
  }

  static com.networknt.schema.Schema schema(String name) throws IOException {
    return schema(name, List.of());
  }

  /// Register the referenced contract documents locally, so validation never fetches a schema.
  static com.networknt.schema.Schema schema(String name, List<String> references)
      throws IOException {
    String address = "https://assembly.invalid/schemas/" + name;
    Path path = Path.of("..", "..", "contracts", "schemas", name);
    String schema = Files.readString(path);
    assertEquals(
        "https://json-schema.org/draft/2020-12/schema",
        JSON.readTree(schema).path("$schema").stringValue());
    var config = SchemaRegistryConfig.builder().locale(java.util.Locale.ROOT).build();
    var documents = new TreeMap<String, String>();
    documents.put(address, schema);
    for (String reference : references) {
      documents.put(
          "https://assembly.invalid/schemas/" + reference,
          Files.readString(path.resolveSibling(reference)));
    }
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(), b -> b.schemas(documents).schemaRegistryConfig(config));
    var loaded = registry.getSchema(SchemaLocation.of(address));
    loaded.initializeValidators();
    return loaded;
  }

  /// Installs the same registered solver used by the command's subprocess tests.
  private static void install(Path site, WorkerListFixtures.Variant variant) throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.installWorld(site, variant));
    mapping.remove("fixture.roads");
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("world.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    WorkerListFixtures.world(site, "min = [0, 0, 0] max = [9, 9, 9]", "\"fixture.transport\"");
    Files.writeString(site.resolve("bay/track.ae"), "transport track {}\n");
  }

  @ParameterizedTest
  @EnumSource(
      value = StoredFiles.class,
      names = {"WITH_REGISTRY", "WITH_REGISTRY_REVERSED"})
  void planningReplaysTheSolveAgainstTheSelectedSnapshot(StoredFiles files) throws Exception {
    install(site, WorkerListFixtures.Variant.ACCEPTANCE);
    snapshot(site, files);
    markers(site, "solve-read-state", "solve-done");
    var selected = List.of("--snapshot", "bda5", "--registry", "0fd2");
    var other = List.of("--snapshot", "be21", "--registry", "0fd2");
    var solve =
        new ArrayList<>(
            List.of(
                "--json",
                "solve",
                "bay.track",
                "--component",
                "fixture.transport",
                "--solver",
                "route"));
    solve.addAll(selected);
    var solved = CaseFiles.run(solve, site);
    var terminal =
        verifyEvents(site, solved, new TerminalExpectation("finished", 0), "captured state");
    var result = terminal.path("result");
    var rejected =
        SolveGuardConformanceTest.check(
            site, List.of(result), JSON.createObjectNode(), false, other);
    assertTrue(
        rejected.path("reason").asString().contains("bay.track has changed snapshot"),
        rejected::toString);
    var review = StaleAcceptance.WorldReview.read(site, List.of(WorldSolverFixture.offer(result)));
    review.commit(selected);

    var plan = new ArrayList<>(List.of("--json", "plan", "--assembly", "bay"));
    plan.addAll(selected);
    var fresh = CaseFiles.run(plan, site);
    assertEquals(0, fresh.status(), fresh.out() + fresh.err());
    // The payload-checking lowerer runs and returns no forms on a fresh solution.
    var freshFindings = JSON.readTree(fresh.out().lines().toList().getLast()).required("findings");
    assertEquals(1, freshFindings.size(), fresh.out());
    assertEquals("sets_no_cells", freshFindings.get(0).required("cause").stringValue());
    // Against another snapshot the accepted solution is stale, so planning waits for a solve and
    // publishes nothing beside the fresh plan.
    List<String> published = plans();
    var stalePlan = new ArrayList<>(List.of("--json", "plan", "--assembly", "bay"));
    stalePlan.addAll(other);
    var stale = CaseFiles.run(stalePlan, site);
    assertEquals(1, stale.status(), stale.out() + stale.err());
    var refusal = JSON.readTree(stale.out().lines().toList().getLast());
    assertEquals("refused", refusal.required("event").stringValue(), stale.out());
    assertEquals("needs_solve", refusal.required("reason").stringValue(), stale.out());
    var findings = refusal.required("findings");
    assertEquals(1, findings.size(), stale.out());
    assertEquals("AE3005", findings.get(0).required("code").stringValue());
    assertEquals("stale", findings.get(0).required("cause").stringValue());
    assertEquals("pending", findings.get(0).required("standing").stringValue());
    assertEquals(published, plans());
  }

  /// The plan directories the site has, sorted.
  private List<String> plans() throws IOException {
    try (var listed = Files.list(site.resolve(".ae-world/plans"))) {
      return listed.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }

  @TestFactory
  Stream<DynamicTest> runsCases() throws IOException {
    return Files.readAllLines(FIXTURE.resolve("cases.txt")).stream()
        .map(Scenario::parse)
        .map(scenario -> dynamicTest(scenario.name(), () -> runScenario(scenario)));
  }

  @TestFactory
  Stream<DynamicTest> retainsDiagnosticFiles() {
    return Stream.of("stopped", "failed")
        .map(name -> dynamicTest(name + "-files", () -> diagnosticFiles(name)));
  }

  private void diagnosticFiles(String name) throws Exception {
    Path caseSite = Files.createTempDirectory(site, name + "-files-");
    install(caseSite, WorkerListFixtures.Variant.SOLVE);
    markers(caseSite, "solve-diagnostics");
    if (name.equals("failed")) markers(caseSite, "solve-fail");
    var run = CaseFiles.run(solveArguments("track", "route", List.of()), caseSite);
    var expected = JSON.readTree(Files.readString(FIXTURE.resolve(name + "-files.json")));
    String outcome = name.equals("failed") ? "solver_failed" : "stopped";
    var terminal = verifyEvents(caseSite, run, new TerminalExpectation(outcome, 1), name);
    assertEquals(expected.path("result").path("outcome"), terminal.path("result").path("outcome"));
    String actualJob = terminal.path("result").path("job").stringValue();
    String expectedJob = expected.path("result").path("job").stringValue();
    assertEquals(
        expected.path("result").path("files").toString().replace(".ae/jobs/", ".ae-world/jobs/"),
        terminal.path("result").path("files").toString().replace(actualJob, expectedJob));
    checkJobs(caseSite, terminal, List.of("save_result"), name, "serve-1");
  }

  /// The expected event outcome or refusal and the CLI status that accompanies it.
  private record TerminalExpectation(String result, int status) {
    static TerminalExpectation parse(String field) {
      String[] parts = field.split(",", -1);
      assertEquals(2, parts.length, field);
      return new TerminalExpectation(parts[0], Integer.parseInt(parts[1]));
    }
  }

  /// The identity and expected observations from a row of the standalone solve fixture.
  private record Scenario(String name, TerminalExpectation terminal, List<String> effects) {
    static Scenario parse(String row) {
      String[] fields = row.split("\\|", -1);
      assertEquals(4, fields.length, row);
      return new Scenario(
          fields[0], TerminalExpectation.parse(fields[2]), List.of(fields[3].split(",", -1)));
    }
  }

  private void runScenario(Scenario scenario) throws Exception {
    String name = scenario.name();
    Path caseSite = Files.createTempDirectory(site, name + "-");
    if (name.equals("usage")) {
      var run = CaseFiles.run(List.of("solve"), caseSite);
      assertEquals(scenario.terminal().status(), run.status());
      assertEquals("", run.out());
      return;
    }

    List<String> args = prepareScenario(caseSite, name);
    Path destination = caseSite.resolve("bay/data/solved/track.answer");
    if (name.equals("collision")) seedCollision(caseSite, scenario, args, destination);
    var design = OriginalDesign.read(caseSite);
    CaseFiles.Run run = run(caseSite, args, name);
    var expected =
        name.equals("pinned") ? new TerminalExpectation("solver_failed", 1) : scenario.terminal();
    var terminal = verifyEvents(caseSite, run, expected, name);

    checkScenarioOutput(caseSite, name, run, terminal, destination);
    design.check(caseSite, name.equals("pinned"));
    assertEquals(INVALID_SERVERS, Files.readString(caseSite.resolve("servers.json")));

    checkWorker(caseSite, scenario);
    checkJobs(
        caseSite,
        terminal,
        name.equals("pinned") ? List.of("save_result") : scenario.effects(),
        name,
        name.equals("collision") ? "serve-2" : "serve-1");
  }

  private static List<String> prepareScenario(Path site, String name) throws Exception {
    install(site, WorkerListFixtures.Variant.SOLVE);
    markers(site, "solve-observe");
    Files.writeString(site.resolve("servers.json"), INVALID_SERVERS);
    String target = "track";
    String solver = "route";
    List<String> options = List.of();
    switch (name) {
      case "done" -> markers(site, "solve-done", "solve-progress");
      case "no-snapshot" -> markers(site, "solve-done", "solve-world-record");
      case "collision" -> markers(site, "solve-done");
      case "compile" -> breakDesign(site);
      case "solver" -> solver = "missing";
      case "solver-target" -> {
        solver = "missing";
        target = "missing";
      }
      case "target" -> target = "missing";
      case "target-kind" -> {
        wrongKind(site);
        target = "missing";
      }
      case "kind" -> {
        wrongKind(site);
        target = "embankment";
      }
      case "kind-library" -> {
        library(site);
        target = "embankment";
      }
      case "failed" -> markers(site, "solve-fail");
      case "io" -> markers(site, "solve-worker-io");
      case "stopped" -> {}
      case "cancelled" -> markers(site, "solve-cancel");
      case "timeout" -> markers(site, "solve-ignore");
      case "pinned" -> markers(site, "solve-ignore", "solve-done");
      case "capture", "capture-solver", "compile-capture", "precedence" -> {
        if (name.equals("precedence")) {
          library(site);
          target = "missing";
        }
        snapshot(site, StoredFiles.SNAPSHOT_ONLY);
        options = List.of("--snapshot", "bda5");
        if (!name.equals("capture")) solver = "missing";
        if (name.equals("compile-capture")) breakDesign(site);
      }
      case "snapshot-missing" -> options = List.of("--snapshot", "f");
      case "snapshot-unique" -> {
        snapshot(site, StoredFiles.WITH_REGISTRY);
        options = List.of("--snapshot", "bda5", "--registry", "0fd2");
        markers(site, "solve-done", "solve-world-record");
      }
      case "snapshot-ambiguous" -> {
        snapshot(site, StoredFiles.WITH_REGISTRY);
        options = List.of("--snapshot", "b");
      }
      case "library" -> library(site);
      default -> throw new AssertionError("unknown solve case " + name);
    }
    return solveArguments(target, solver, options);
  }

  private static List<String> solveArguments(String target, String solver, List<String> options) {
    var arguments =
        new ArrayList<>(
            List.of(
                "--json",
                "solve",
                "--assembly",
                "bay",
                target,
                "--component",
                "fixture.transport",
                "--solver",
                solver));
    arguments.addAll(options);
    return arguments;
  }

  private static void breakDesign(Path site) throws IOException {
    Files.writeString(site.resolve("bay/track.ae"), "transport track {\n");
  }

  /// Seeds the destination with a real proposal so the second run must offer its old fingerprint.
  private static void seedCollision(
      Path site, Scenario scenario, List<String> args, Path destination) throws IOException {
    String name = scenario.name();
    var first = verifyEvents(site, CaseFiles.run(args, site), scenario.terminal(), name);
    checkJobs(site, first, scenario.effects(), name, "serve-1");
    Files.createDirectories(destination.getParent());
    Files.copy(
        site.resolve(".ae-world/jobs")
            .resolve(first.path("result").path("job").asString())
            .resolve("solution"),
        destination);
    WorldSolverFixture.bind(site, "track", "answer");
  }

  private static void checkScenarioOutput(
      Path site, String name, CaseFiles.Run run, JsonNode terminal, Path destination)
      throws IOException {
    switch (name) {
      case "done" -> {
        var progress = JSON.readTree(run.out().lines().toList().get(1));
        assertEquals("progress", progress.path("event").stringValue());
        assertEquals(1, progress.path("done").intValue());
      }
      case "no-snapshot" ->
          assertEquals(
              "Unknown cell at 0,0,0", Files.readString(site.resolve("solve-world-value")));
      case "snapshot-unique" ->
          assertEquals("minecraft:chest", Files.readString(site.resolve("solve-world-value")));
      case "pinned" -> {
        assertTrue(terminal.path("result").path("edit").isNull(), terminal::toString);
        assertTrue(Files.notExists(site.resolve(".ae-world/bindings/bay.json")));
      }
      case "collision" -> {
        var offer = terminal.path("result").path("edit").path("documentChanges").path(0);
        assertEquals(destination.toRealPath().toUri().toString(), offer.path("newUri").asString());
        assertEquals(
            Fingerprint.of(Files.readAllBytes(destination)).text(),
            offer.path("previousFingerprint").asString());
      }
      default -> {}
    }
    if (!name.equals("collision")) assertTrue(Files.notExists(site.resolve("bay/data")));
  }

  /// The design on disk before solve, which can include a track held in a locked library.
  private record OriginalDesign(String siteText, Optional<String> trackText) {
    static OriginalDesign read(Path site) throws IOException {
      Path track = site.resolve("bay/track.ae");
      return new OriginalDesign(
          Files.readString(site.resolve("world.ae")),
          Files.exists(track) ? Optional.of(Files.readString(track)) : Optional.empty());
    }

    void check(Path site, boolean replacedSite) throws IOException {
      assertEquals(
          replacedSite ? CHANGED_SITE : siteText, Files.readString(site.resolve("world.ae")));
      Path track = site.resolve("bay/track.ae");
      assertEquals(trackText.isPresent(), Files.exists(track), "track.ae presence");
      if (trackText.isPresent()) {
        assertEquals(trackText.orElseThrow(), Files.readString(track));
      }
    }
  }

  private static void checkWorker(Path site, Scenario scenario) throws IOException {
    Path called = site.resolve("solve-called");
    boolean started = scenario.effects().contains("start");
    assertEquals(started, Files.exists(called), scenario.name());
    if (started) {
      long pid = Long.parseLong(Files.readString(called));
      assertTrue(
          ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isEmpty(),
          "solver process still running: " + pid);
    } else {
      assertTrue(Files.notExists(site.resolve(".ae-world/jobs")), scenario.name());
    }
  }

  private static JsonNode verifyEvents(
      Path site, CaseFiles.Run run, TerminalExpectation expected, String name) throws IOException {
    assertEquals(expected.status(), run.status(), name + ": " + run.err());
    assertEquals("", run.err());
    assertTrue(run.out().endsWith("\n"));
    var lines = run.out().lines().toList();
    assertTrue(!lines.isEmpty(), name);

    var schema = eventsSchema();
    for (String line : lines) {
      byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
      var parsed = CanonicalJson.read(bytes);
      assertTrue(parsed instanceof ReadResult.Accepted, line);
      assertEquals(
          line,
          new String(
              CanonicalJson.write(((ReadResult.Accepted) parsed).value()), StandardCharsets.UTF_8));
      assertTrue(schema.validate(JSON.readTree(line)).isEmpty(), line);
    }

    var terminal = JSON.readTree(lines.getLast());
    var offered = terminal.path("result");
    if (offered.path("edit").isObject())
      StaleAcceptance.WorldReview.read(site, List.of(WorldSolverFixture.offer(offered)));
    String result = expected.result();
    String event =
        result.equals("finished")
            ? "finished"
            : result.equals("io") || result.equals("cancel_timeout") ? "failed" : "refused";
    assertEquals(event, terminal.path("event").stringValue());

    if (result.equals("finished"))
      assertEquals("done", terminal.path("result").path("outcome").stringValue());
    if (result.equals("stopped"))
      assertEquals("stopped", terminal.path("result").path("outcome").stringValue());
    if (result.equals("solver_failed"))
      assertEquals("failed", terminal.path("result").path("outcome").stringValue());
    if (result.equals("cancel_timeout"))
      assertEquals("cancel_timeout", terminal.path("fault").path("invariant").stringValue());
    if (result.equals("io")) assertEquals("io", terminal.path("fault").path("kind").stringValue());

    if (List.of(
            "incomplete_capture",
            "unknown_solver",
            "unknown_element",
            "wrong_kind",
            "locked_library",
            "stopped",
            "solver_failed",
            "cancelled")
        .contains(result))
      assertTrue(lines.getLast().contains("\"cause\":\"" + result + "\""), lines.getLast());
    assertEquals("started", JSON.readTree(lines.getFirst()).path("event").stringValue());
    for (int index = 1; index < lines.size() - 1; index++)
      assertEquals("progress", JSON.readTree(lines.get(index)).path("event").stringValue());
    return terminal;
  }

  private static void markers(Path site, String... names) throws IOException {
    for (String name : names) Files.writeString(site.resolve(name), "");
  }

  private static void wrongKind(Path site) throws IOException {
    Files.writeString(
        site.resolve("world.ae"),
        "world hall { language = 1 format = 2 uses = [\"fixture.transport\", \"fixture.earthworks\"] }");
    Files.writeString(site.resolve("bay/bank.ae"), "bank embankment { width = 1 }\n");
  }

  private static void snapshot(Path site, StoredFiles files) throws IOException {
    Path snapshots = site.resolve(".ae-world/snapshots");
    Files.createDirectories(snapshots);

    String first = "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json";
    String second = "be21214ec88dd5ea67af5ec4593ff599ea215a16c3bd9b78735ed98dab36beb2.json";
    Path box = FIXTURE.resolveSibling("plan-directory/one-box/.ae/snapshots").resolve(first);
    Path biomes = FIXTURE.resolveSibling("renders/inputs/biomes/.ae/snapshots").resolve(second);
    if (files == StoredFiles.WITH_REGISTRY_REVERSED) Files.copy(biomes, snapshots.resolve(second));
    Files.copy(box, snapshots.resolve(first));
    if (files == StoredFiles.WITH_REGISTRY) Files.copy(biomes, snapshots.resolve(second));

    if (files != StoredFiles.SNAPSHOT_ONLY) {
      String name = "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json";
      Path registries = site.resolve(".ae-world/registry");
      Files.createDirectories(registries);
      Files.copy(
          Path.of(
              System.getProperty("assembly.fixtureRoot"),
              "plan-directory",
              "one-box",
              ".ae",
              "registry",
              name),
          registries.resolve(name));
    }
  }

  private static CaseFiles.Run run(Path site, List<String> args, String name) throws Exception {
    if (!List.of("cancelled", "timeout", "pinned").contains(name)) return CaseFiles.run(args, site);
    try (var command = new RunningSolve(site, args)) {
      command.awaitWorker();
      if (name.equals("pinned")) {
        Files.writeString(site.resolve("world.ae"), CHANGED_SITE);
        Files.delete(site.resolve("solve-ignore"));
      } else {
        command.thread.interrupt();
      }
      return command.result.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }
  }

  /// Owns the command thread so an interrupt reaches the CLI and any failure reaches the test.
  private static final class RunningSolve implements AutoCloseable {
    private final Path site;
    private final FutureTask<CaseFiles.Run> result;
    private final Thread thread;

    RunningSolve(Path site, List<String> args) {
      this.site = site;
      result = new FutureTask<>(() -> CaseFiles.run(args, site));
      thread = Thread.ofPlatform().daemon().name("conformance-solve").start(result);
    }

    void awaitWorker() throws Exception {
      if (FixtureCheckpoints.await(site, TIMEOUT, result::isDone, "solve-waiting").isPresent()) {
        return;
      }
      if (result.isDone()) {
        var early = result.get();
        throw new AssertionError(
            "solve exited with "
                + early.status()
                + " before its worker was ready:\n"
                + early.printed());
      }
      throw new AssertionError("solver did not publish solve-waiting");
    }

    @Override
    public void close() throws IOException {
      IOException releaseFailure = null;
      try {
        Files.deleteIfExists(site.resolve("solve-ignore"));
      } catch (IOException failure) {
        releaseFailure = failure;
      }
      try {
        stopThread();
      } catch (IOException stopFailure) {
        if (releaseFailure == null) throw stopFailure;
        releaseFailure.addSuppressed(stopFailure);
      }
      if (releaseFailure != null) throw releaseFailure;
    }

    private void stopThread() throws IOException {
      if (!result.isDone()) thread.interrupt();
      try {
        if (!thread.join(TIMEOUT)) throw new IOException("solve command thread did not exit");
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while joining the solve command", failure);
      }
    }
  }

  private static void library(Path site) throws IOException {
    wrongKind(site);
    byte[] declaration =
        "{\"uses\":[\"fixture.earthworks\",\"fixture.transport\"]}\n"
            .getBytes(StandardCharsets.UTF_8);
    byte[] track = Files.readAllBytes(site.resolve("bay/track.ae"));
    byte[] bank = Files.readAllBytes(site.resolve("bay/bank.ae"));

    var digest =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    libraryEntry("bank.ae", bank),
                    libraryEntry("library.json", declaration),
                    libraryEntry("track.ae", track))));
    Path path = site.resolve(".ae-world/libraries").resolve(digest.digits());
    Files.createDirectories(path);
    Files.write(path.resolve("library.json"), declaration);
    Files.write(path.resolve("track.ae"), track);
    Files.write(path.resolve("bank.ae"), bank);
    Files.delete(site.resolve("bay/track.ae"));
    Files.delete(site.resolve("bay/bank.ae"));

    String lock = Files.readString(site.resolve("world.lock"));
    Files.writeString(
        site.resolve("world.lock"),
        lock.replace(
            "\"libraries\":{}", "\"libraries\":{\"fixture.halls\":\"" + digest.text() + "\"}"));
  }

  private static JsonArray libraryEntry(String name, byte[] bytes) {
    return new JsonArray(
        List.of(new JsonString(name), new JsonString(Fingerprint.of(bytes).text())));
  }

  private static void checkJobs(
      Path site, JsonNode terminal, List<String> effects, String name, String owner)
      throws IOException {
    Path jobs = site.resolve(".ae-world/jobs");
    if (effects.contains("save_result")) {
      String job = terminal.path("result").path("job").stringValue();
      Path directory = jobs.resolve(job);
      assertTrue(Files.isDirectory(directory), name);
      String saved = Files.readString(directory.resolve("result.json"));
      assertEquals(terminal.path("result").toString() + "\n", saved);
      assertEquals(job + "\n", Files.readString(jobs.resolve(owner)));

      try (var channel =
              java.nio.channels.FileChannel.open(
                  jobs.resolve(owner), java.nio.file.StandardOpenOption.WRITE);
          var lock = channel.tryLock()) {
        assertTrue(lock != null);
      }
      for (var file : terminal.path("result").path("files")) {
        assertTrue(Files.exists(site.resolve(file.stringValue())), file.toString());
      }

      List<String> declared = new ArrayList<>();
      terminal.path("result").path("files").forEach(file -> declared.add(file.stringValue()));
      try (var walk = Files.walk(directory)) {
        List<String> actual =
            walk.filter(path -> !Files.isDirectory(path))
                .filter(path -> !path.equals(directory.resolve("worker.log")))
                .filter(path -> !path.equals(directory.resolve("result.json")))
                .map(path -> site.relativize(path).toString().replace('\\', '/'))
                .sorted()
                .toList();
        assertEquals(actual, declared);
      }
      assertEquals(
          effects.contains("save_data") || effects.contains("save_solution"),
          Files.exists(directory.resolve("solution")));

      if (Files.exists(directory.resolve("solution"))) {
        var payload =
            org.assemblyengine.engine.Engine.solvedPayload(
                Files.readAllBytes(directory.resolve("solution")), "answer");
        byte[] bytes = new byte[payload.remaining()];
        payload.get(bytes);
        org.junit.jupiter.api.Assertions.assertArrayEquals(new byte[] {1, 2, 3}, bytes);
      }
    } else if (Files.exists(jobs)) {
      try (var entries = Files.list(jobs)) {
        assertEquals(0, entries.count(), name);
      }
    }
  }
}
