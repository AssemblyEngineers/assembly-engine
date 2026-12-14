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
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Exercises the independent command-line examples against the command.
class SolveConformanceTest {
  private static final Path FIXTURE = Path.of(System.getProperty("assembly.fixtureRoot"), "solve");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int WAIT_ATTEMPTS = 3000;
  private static final int POLL_MILLIS = 10;
  private static final int JOIN_MILLIS = 30000;
  @TempDir Path site;

  /// Selects which stored world inputs the case installs.
  private enum StoredFiles {
    SNAPSHOT_ONLY,
    WITH_REGISTRY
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
    if (!fields[0].equals("-")) args.addAll(List.of(fields[0].split(",")));
    var run = CaseFiles.run(args, site);
    assertEquals(2, run.status());
    assertEquals("", run.out());
    assertTrue(run.err().contains("AE1003 " + fields[1] + ":"), run.err());
    try (var entries = Files.list(site)) {
      assertEquals(0, entries.count());
    }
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
    install();
    marker("solve-progress");
    var run =
        CaseFiles.run(
            List.of("solve", "track", "--component", "fixture.transport", "--solver", "route"),
            site);
    assertEquals(1, run.status());
    assertEquals("", run.err());
    var lines = run.out().lines().toList();
    assertEquals(2, lines.size());
    assertTrue(lines.getFirst().startsWith("result: "));
    assertEquals("AE8026 stopped: The solve for track cannot finish: stopped.", lines.getLast());
    String result = lines.getFirst().substring("result: ".length());
    String job = JSON.readTree(result).path("job").stringValue();
    assertEquals(
        result + "\n",
        Files.readString(site.resolve(".ae/jobs").resolve(job).resolve("result.json")));
  }

  /// Loads the contract schema from the same registered address as the fixture checker.
  static com.networknt.schema.Schema eventsSchema() throws IOException {
    String name = "solve-events.schema.json";
    String address = "https://assembly.invalid/schemas/" + name;
    Path path = Path.of("..", "..", "contracts", "schemas", name);
    String schema = Files.readString(path);
    assertEquals(
        "https://json-schema.org/draft/2020-12/schema",
        JSON.readTree(schema).path("$schema").stringValue());
    var config = SchemaRegistryConfig.builder().locale(java.util.Locale.ROOT).build();
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(),
            b -> b.schemas(Map.of(address, schema)).schemaRegistryConfig(config));
    var loaded = registry.getSchema(SchemaLocation.of(address));
    loaded.initializeValidators();
    return loaded;
  }

  /// Installs the same registered solver used by the command's subprocess tests.
  private void install() throws Exception {
    install(WorkerListFixtures.Variant.SOLVE);
  }

  private void install(WorkerListFixtures.Variant variant) throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.install(site, variant));
    mapping.remove("fixture.roads");
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
  }

  @Test
  void planningReplaysTheSolveAgainstTheSelectedSnapshot() throws Exception {
    install(WorkerListFixtures.Variant.ACCEPTANCE);
    snapshot(StoredFiles.WITH_REGISTRY);
    marker("solve-read-state");
    marker("solve-done");
    var solved =
        CaseFiles.run(
            List.of(
                "--json",
                "solve",
                "track",
                "--component",
                "fixture.transport",
                "--solver",
                "route",
                "--snapshot",
                "bda5",
                "--registry",
                "0fd2"),
            site);
    var terminal = verifyEvents(solved, "finished,0", "captured state");
    String job = terminal.path("result").path("job").stringValue();
    Path accepted = Files.createDirectories(site.resolve("data/solved")).resolve("track.answer");
    Files.copy(site.resolve(".ae/jobs").resolve(job).resolve("solution"), accepted);

    var fresh =
        CaseFiles.run(List.of("--json", "plan", "--snapshot", "bda5", "--registry", "0fd2"), site);
    assertEquals(0, fresh.status(), fresh.out() + fresh.err());
    // The payload-checking lowerer runs and returns no forms on a fresh solution.
    var freshFindings = JSON.readTree(fresh.out().lines().toList().getLast()).required("findings");
    assertEquals(1, freshFindings.size(), fresh.out());
    assertEquals("sets_no_cells", freshFindings.get(0).required("cause").stringValue());
    // Against another snapshot the accepted solution is stale, so planning waits for a solve and
    // publishes nothing beside the fresh plan.
    List<String> published = plans();
    var stale =
        CaseFiles.run(List.of("--json", "plan", "--snapshot", "be21", "--registry", "0fd2"), site);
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
    try (var listed = Files.list(site.resolve(".ae/plans"))) {
      return listed.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }

  @TestFactory
  Stream<DynamicTest> runsCases() throws IOException {
    return Files.readAllLines(FIXTURE.resolve("cases.txt")).stream()
        .map(line -> line.split("\\|", -1))
        .map(fields -> dynamicTest(fields[0], () -> runCase(fields)));
  }

  @TestFactory
  Stream<DynamicTest> retainsDiagnosticFiles() {
    return Stream.of("stopped", "failed")
        .map(name -> dynamicTest(name + "-files", () -> diagnosticFiles(name)));
  }

  private void diagnosticFiles(String name) throws Exception {
    Path root = site;
    site = Files.createTempDirectory(root, name + "-files-");
    try {
      install();
      marker("solve-diagnostics");
      if (name.equals("failed")) marker("solve-fail");
      var run =
          CaseFiles.run(
              List.of(
                  "--json",
                  "solve",
                  "track",
                  "--component",
                  "fixture.transport",
                  "--solver",
                  "route"),
              site);
      var expected = JSON.readTree(Files.readString(FIXTURE.resolve(name + "-files.json")));
      String outcome = name.equals("failed") ? "solver_failed" : "stopped";
      var terminal = verifyEvents(run, outcome + ",1", name);
      assertEquals(
          expected.path("result").path("outcome"), terminal.path("result").path("outcome"));
      String actualJob = terminal.path("result").path("job").stringValue();
      String expectedJob = expected.path("result").path("job").stringValue();
      assertEquals(
          expected.path("result").path("files").toString(),
          terminal.path("result").path("files").toString().replace(actualJob, expectedJob));
      checkJobs(terminal, "save_result", name, "serve-1");
    } finally {
      site = root;
    }
  }

  private void runCase(String[] fields) throws Exception {
    Path root = site;
    site = Files.createTempDirectory(root, fields[0] + "-");
    try {
      runScenario(fields);
    } finally {
      site = root;
    }
  }

  private void runScenario(String[] fields) throws Exception {
    assertEquals(4, fields.length);
    String name = fields[0];
    if (name.equals("usage")) {
      var run = CaseFiles.run(List.of("solve"), site);
      assertEquals(2, run.status());
      assertEquals("", run.out());
      return;
    }

    install();
    marker("solve-observe");
    Files.writeString(site.resolve("servers.json"), "invalid server configuration");
    String target = "track";
    String solver = "route";
    var options = new ArrayList<String>();
    switch (name) {
      case "done" -> {
        marker("solve-done");
        marker("solve-progress");
      }
      case "no-snapshot" -> {
        marker("solve-done");
        marker("solve-world-record");
      }
      case "collision" -> marker("solve-done");
      case "compile" -> Files.writeString(site.resolve("track.ae"), "transport track {\n");
      case "solver" -> solver = "missing";
      case "solver-target" -> {
        solver = "missing";
        target = "missing";
      }
      case "target" -> target = "missing";
      case "target-kind" -> {
        wrongKind();
        target = "missing";
      }
      case "kind" -> {
        wrongKind();
        target = "embankment";
      }
      case "kind-library" -> {
        library();
        target = "embankment";
      }
      case "failed" -> marker("solve-fail");
      case "io" -> marker("solve-worker-io");
      case "stopped" -> {}
      case "cancelled" -> marker("solve-cancel");
      case "timeout" -> marker("solve-ignore");
      case "pinned" -> {
        marker("solve-ignore");
        marker("solve-done");
      }
      case "capture", "capture-solver", "compile-capture", "precedence" -> {
        if (name.equals("precedence")) {
          library();
          target = "missing";
        }
        snapshot(StoredFiles.SNAPSHOT_ONLY);
        options.addAll(List.of("--snapshot", "bda5"));
        if (!name.equals("capture")) solver = "missing";
        if (name.equals("compile-capture"))
          Files.writeString(site.resolve("track.ae"), "transport track {\n");
      }
      case "snapshot-missing" -> options.addAll(List.of("--snapshot", "f"));
      case "snapshot-unique" -> {
        snapshot(StoredFiles.WITH_REGISTRY);
        options.addAll(List.of("--snapshot", "bda5", "--registry", "0fd2"));
        marker("solve-done");
        marker("solve-world-record");
      }
      case "snapshot-ambiguous" -> {
        snapshot(StoredFiles.WITH_REGISTRY);
        options.addAll(List.of("--snapshot", "b"));
      }
      case "library" -> library();
      default -> throw new IllegalStateException("unknown solve case " + name);
    }

    var args =
        new ArrayList<>(
            List.of(
                "--json", "solve", target, "--component", "fixture.transport", "--solver", solver));
    args.addAll(options);
    Path destination = site.resolve("data/solved/track.answer");
    if (name.equals("collision")) {
      var first = verifyEvents(run(args, name), fields[2], name);
      checkJobs(first, fields[3], name, "serve-1");
      Files.createDirectories(destination.getParent());
      Files.copy(
          site.resolve(".ae/jobs")
              .resolve(first.path("result").path("job").asString())
              .resolve("solution"),
          destination);
    }
    String originalSite = Files.readString(site.resolve("site.ae"));
    String originalTrack =
        Files.exists(site.resolve("track.ae")) ? Files.readString(site.resolve("track.ae")) : null;
    CaseFiles.Run run = run(args, name);
    var terminal = verifyEvents(run, fields[2], name);

    if (name.equals("done")) {
      var progress = JSON.readTree(run.out().lines().toList().get(1));
      assertEquals("progress", progress.path("event").stringValue());
      assertEquals(1, progress.path("done").intValue());
    }

    if (name.equals("no-snapshot"))
      assertEquals("Unknown cell at 0,0,0", Files.readString(site.resolve("solve-world-value")));
    if (name.equals("snapshot-unique"))
      assertEquals("minecraft:chest", Files.readString(site.resolve("solve-world-value")));
    if (name.equals("pinned"))
      assertEquals(
          "solved:9", terminal.path("result").path("report").path("summary").stringValue());
    if (name.equals("collision")) {
      var offer = terminal.path("result").path("edit").path("documentChanges").path(0);
      assertEquals(destination.toRealPath().toUri().toString(), offer.path("newUri").asString());
      assertEquals(
          Fingerprint.of(Files.readAllBytes(destination)).text(),
          offer.path("previousFingerprint").asString());
    } else assertTrue(Files.notExists(site.resolve("data")));

    if (!name.equals("pinned"))
      assertEquals(originalSite, Files.readString(site.resolve("site.ae")));
    if (originalTrack != null)
      assertEquals(originalTrack, Files.readString(site.resolve("track.ae")));
    assertEquals("invalid server configuration", Files.readString(site.resolve("servers.json")));
    assertEquals(fields[3].contains("start"), Files.exists(site.resolve("solve-called")));
    if (fields[3].contains("start")) {
      long pid = Long.parseLong(Files.readString(site.resolve("solve-called")));
      assertTrue(ProcessHandle.of(pid).isEmpty() || !ProcessHandle.of(pid).orElseThrow().isAlive());
    } else assertTrue(Files.notExists(site.resolve(".ae/jobs")));
    checkJobs(terminal, fields[3], name, name.equals("collision") ? "serve-2" : "serve-1");
  }

  private tools.jackson.databind.JsonNode verifyEvents(
      CaseFiles.Run run, String expectedResult, String name) throws IOException {
    String[] expected = expectedResult.split(",", -1);
    assertEquals(Integer.parseInt(expected[1]), run.status(), name + ": " + run.err());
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
      OfferDecoder.decode(
          site.toRealPath(), new OfferEnvelope(OfferEnvelope.Transport.STANDALONE, offered));
    String result = expected[0];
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

  private void marker(String name) throws IOException {
    Files.writeString(site.resolve(name), "");
  }

  private void wrongKind() throws IOException {
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\", \"fixture.earthworks\"] }");
    Files.writeString(site.resolve("bank.ae"), "bank embankment { width = 1 }\n");
  }

  private void snapshot(StoredFiles files) throws IOException {
    Path snapshots = site.resolve(".ae/snapshots");
    Files.createDirectories(snapshots);

    String first = "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json";
    String second = "be21214ec88dd5ea67af5ec4593ff599ea215a16c3bd9b78735ed98dab36beb2.json";
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "plan-directory",
            "one-box",
            ".ae",
            "snapshots",
            first),
        snapshots.resolve(first));

    if (files == StoredFiles.WITH_REGISTRY) {
      Files.copy(
          Path.of(
              System.getProperty("assembly.fixtureRoot"),
              "renders",
              "inputs",
              "biomes",
              ".ae",
              "snapshots",
              second),
          snapshots.resolve(second));
      String name = "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json";
      Path registries = site.resolve(".ae/registry");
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

  private CaseFiles.Run run(List<String> args, String name) throws Exception {
    if (!List.of("cancelled", "timeout", "pinned").contains(name)) return CaseFiles.run(args, site);
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var status = new AtomicInteger(-1);
    var thread =
        new Thread(
            () -> status.set(Ae.run(args, site, new PrintStream(out), new PrintStream(err))));
    thread.start();

    try {
      for (int attempt = 0;
          attempt < WAIT_ATTEMPTS && Files.notExists(site.resolve("solve-waiting"));
          attempt++) Thread.sleep(POLL_MILLIS);
      assertTrue(Files.exists(site.resolve("solve-waiting")));
      if (name.equals("pinned")) {
        Files.writeString(site.resolve("site.ae"), "invalid changed site");
        Files.delete(site.resolve("solve-ignore"));
      } else thread.interrupt();
      thread.join(JOIN_MILLIS);
      assertTrue(!thread.isAlive());
    } finally {
      Files.deleteIfExists(site.resolve("solve-ignore"));
      if (thread.isAlive()) {
        thread.interrupt();
        thread.join(JOIN_MILLIS);
      }
    }
    return new CaseFiles.Run(
        status.get(), out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private void library() throws IOException {
    wrongKind();
    byte[] declaration =
        "{\"uses\":[\"fixture.earthworks\",\"fixture.transport\"]}\n"
            .getBytes(StandardCharsets.UTF_8);
    byte[] track = Files.readAllBytes(site.resolve("track.ae"));
    byte[] bank = Files.readAllBytes(site.resolve("bank.ae"));

    var digest =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    libraryEntry("bank.ae", bank),
                    libraryEntry("library.json", declaration),
                    libraryEntry("track.ae", track))));
    Path path = site.resolve(".ae/libraries").resolve(digest.digits());
    Files.createDirectories(path);
    Files.write(path.resolve("library.json"), declaration);
    Files.write(path.resolve("track.ae"), track);
    Files.write(path.resolve("bank.ae"), bank);
    Files.delete(site.resolve("track.ae"));
    Files.delete(site.resolve("bank.ae"));

    String lock = Files.readString(site.resolve("ae.lock"));
    Files.writeString(
        site.resolve("ae.lock"),
        lock.replace(
            "\"libraries\":{}", "\"libraries\":{\"fixture.halls\":\"" + digest.text() + "\"}"));
  }

  private static JsonArray libraryEntry(String name, byte[] bytes) {
    return new JsonArray(
        List.of(new JsonString(name), new JsonString(Fingerprint.of(bytes).text())));
  }

  private void checkJobs(
      tools.jackson.databind.JsonNode terminal, String effects, String name, String owner)
      throws IOException {
    Path jobs = site.resolve(".ae/jobs");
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
