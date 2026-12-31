package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// Runs fixture observations through the worker that owns the solve.
class JobsRuntimeConformanceTest {
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int FIXTURE_FIELD_COUNT = 4;
  private static final int INPUT_CASE_FIELD_COUNT = 5;
  private static final int WORKER_TIMEOUT_SECONDS = 30;
  private static final int PIPE_BUFFER_SIZE = 8192;
  private static final int SERVER_CANCELLED_ERROR_CODE = -32002;
  private static final int EXPECTED_LOG_LINE_COUNT = 2;
  private static final int MAXIMUM_STATUS_FIELDS = 3;
  private static final int COMPONENT_DIGEST_PREFIX_LENGTH = 7;
  private static final int INITIAL_LOAD_ID = 0;
  private static final int JOB_MESSAGE_ID = 1;
  private static final int FIRST_FIXTURE_FIELD_INDEX = 0;
  private static final int FIRST_TOOL_FIXTURE_FIELD_COUNT = 4;
  private static final int KNOWN_BLOCK_X = 2;
  private static final int KNOWN_BLOCK_Y = 64;
  private static final int KNOWN_BLOCK_Z = -3;
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  private static final String SNAPSHOT =
      "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final Delivery.Retained MISSING_CAPTURE =
      new Delivery.Retained(Optional.of("snapshot"), false, Optional.empty());
  private static final List<String> START_CASES =
      List.of(
          "missing-capture",
          "blocked-before-missing",
          "params-before-missing",
          "missing-before-unknown");
  private static final List<String> TOOL_CASES = List.of("tool-params-first", "tool-blocked-first");
  private static final List<String> WORLD_CASES =
      List.of("snapshot-unknown", "snapshot-air", "no-selection");
  private static final List<String> STRANDED_STARTS = List.of("incomplete-capture", "missing-pack");
  private static final List<String> READINESS_CASES =
      List.of("readiness-before-missing", "tool-readiness-first");

  @TempDir Path site;

  @BeforeEach
  void putTheMarkerOfAPartRegisteredInThisJvmInTheSite() {
    System.setProperty("assembly.rolesMarker", site.resolve("roads-registered").toString());
  }

  @AfterEach
  void clearMarkers() {
    System.clearProperty("assembly.observedToolMarker");
    System.clearProperty("assembly.rolesMarker");
  }

  @TestFactory
  Stream<DynamicTest> startRefusals() {
    assertFalse(START_CASES.isEmpty());
    return START_CASES.stream().map(name -> dynamicTest(name, () -> startRefusal(name)));
  }

  private void startRefusal(String name) throws Exception {
    String[] fields =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(FIXTURE_FIELD_COUNT, fields.length);
    assertEquals("start", fields[0]);
    assertEquals("missing", fields[2]);
    String params =
        fields[1].equals("params")
            ? "{}"
            : "{\"component\":\"fixture.transport\",\"solver\":\""
                + (fields[1].equals("unknown") ? "missing" : "route")
                + "\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}";
    JsonObject request = json("{\"id\":1,\"method\":\"ae/job/start\",\"params\":" + params + "}");
    var retained =
        new Delivery.Retained(
            Optional.of("snapshot"), fields[1].equals("blocked"), Optional.empty());
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    runJobStart(site, new WorkerTools(site, new WorkerLists(site)), channel, request, retained);
    assertRefusal(output, fields[3]);
    assertTrue(Files.notExists(site.resolve(".ae/jobs")));
    assertTrue(JobRecords.registered(output.toByteArray()).isEmpty());
  }

  @TestFactory
  Stream<DynamicTest> toolRefusals() {
    assertFalse(TOOL_CASES.isEmpty());
    return TOOL_CASES.stream().map(name -> dynamicTest(name, () -> toolRefusal(name)));
  }

  @TestFactory
  Stream<DynamicTest> selectedWorld() {
    return WORLD_CASES.stream().map(name -> dynamicTest(name, () -> world(name)));
  }

  @TestFactory
  Stream<DynamicTest> strandedStarts() {
    return STRANDED_STARTS.stream().map(name -> dynamicTest(name, () -> strandedStart(name)));
  }

  @TestFactory
  Stream<DynamicTest> frontReadiness() {
    return READINESS_CASES.stream().map(name -> dynamicTest(name, () -> readiness(name)));
  }

  private void readiness(String name) throws Exception {
    Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(site.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    String[] fields =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    boolean job = fields[0].equals("start");
    assertEquals("uninitialized", fields[job ? 1 : 2]);
    assertEquals("missing", fields[job ? 2 : 3]);
    assertEquals("server_not_initialized", fields[job ? 3 : 4]);
    var client = new PipedOutputStream();
    var input = new PipedInputStream(client, PIPE_BUFFER_SIZE);
    var replies = new PipedInputStream(PIPE_BUFFER_SIZE);
    var output = new PrintStream(new PipedOutputStream(replies), true, StandardCharsets.UTF_8);
    var server =
        CompletableFuture.supplyAsync(() ->
            Ae.run(
                List.of("serve"),
                site,
                input,
                new Ae.Output(output, new PrintStream(new ByteArrayOutputStream()), Ansi.OFF)));
    try {
      String method = job ? "ae/job/start" : "ae/tool/begin";
      byte[] body =
          ("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{}}")
              .getBytes(StandardCharsets.UTF_8);
      client.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      client.write(body);
      client.flush();
      var response =
          CompletableFuture.supplyAsync(
                  () -> {
                    try {
                      var header = new ByteArrayOutputStream();
                      while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n"))
                        header.write(replies.read());
                      String text = header.toString(StandardCharsets.US_ASCII);
                      int length =
                          Integer.parseInt(
                              text.substring("Content-Length: ".length(), text.indexOf('\r')));
                      return (JsonObject)
                          ((ReadResult.Accepted)
                                  CanonicalJson.readValue(replies.readNBytes(length)))
                              .value();
                    } catch (IOException failure) {
                      throw new UncheckedIOException(failure);
                    }
                  })
              .get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      var error = (JsonObject) response.members().get("error");
      assertEquals(new JsonInteger(SERVER_CANCELLED_ERROR_CODE), error.members().get("code"));
      assertEquals(
          json("{\"message\":\"Server not initialized\"}").members().get("message"),
          error.members().get("message"));
    } finally {
      client.close();
      server.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      replies.close();
    }
  }

  private void strandedStart(String name) throws Exception {
    var expected = strandedCase(name);
    Path root = Files.createDirectory(site.resolve(name));
    var retained = strandedCapture(root, expected.missingPack());
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    runJobStart(
        root,
        new WorkerTools(root, new WorkerLists(root)),
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    var error =
        (JsonObject)
            JobRecords.message(output.toByteArray(), JOB_MESSAGE_ID).members().get("error");
    assertEquals(new JsonInteger(expected.code()), error.members().get("code"), name);
    assertEquals(new JsonString(expected.message()), error.members().get("message"), name);
    assertTrue(Files.notExists(root.resolve(".ae/jobs")));
    assertTrue(Files.notExists(root.resolve("solve-waiting")));
    assertTrue(JobRecords.registered(output.toByteArray()).isEmpty());
  }

  /// Chooses which input is missing and records the refusal before a job may be allocated.
  private record StrandedCase(boolean missingPack, int code, String message) {}

  private static StrandedCase strandedCase(String name) throws IOException {
    Path fixture =
        Path.of(System.getProperty("assembly.fixtureRoot"), "stranded", name, "case.txt");
    List<String> lines =
        Files.readAllLines(fixture).stream().filter(line -> !line.startsWith("#")).toList();
    assertEquals(EXPECTED_LOG_LINE_COUNT, lines.size());
    boolean missingPack = lines.getFirst().equals("missing-pack");
    assertTrue(missingPack || lines.getFirst().equals("missing-registry"));
    String[] expected = lines.getLast().split(" ", MAXIMUM_STATUS_FIELDS);
    assertEquals("start-error", expected[0]);
    return new StrandedCase(missingPack, Integer.parseInt(expected[1]), expected[2]);
  }

  private static Delivery.Retained strandedCapture(Path root, boolean missingPack)
      throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.install(root, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    Optional<String> packPath = Optional.empty();
    if (missingPack) {
      String pack = WorkerListFixtures.installPhysics(root);
      mapping.put("fixture.physics", pack);
      packPath =
          Optional.of(".ae/components/" + pack.substring(COMPONENT_DIGEST_PREFIX_LENGTH) + ".jar");
    }
    TransportJobSite.writeLock(root, mapping);
    String uses =
        missingPack ? "\"fixture.transport\",\"fixture.physics\"" : "\"fixture.transport\"";
    Files.writeString(
        root.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = ["
            + uses
            + "] }");
    Files.writeString(root.resolve("track.ae"), "transport track {}\n");
    var inputs = installStrandedInputs(root, missingPack);
    var checkpoint = WorkerListFixtures.checkpoint(root, inputs);
    if (packPath.isPresent()) checkpoint = withoutPack(checkpoint, packPath.orElseThrow());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            List.of(),
            Optional.of(checkpoint),
            INITIAL_LOAD_ID,
            TransportJobSite.current(root));
    return new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
  }

  private static EditorInputs installStrandedInputs(Path root, boolean missingPack)
      throws IOException {
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "tiled-snapshots",
            "pool",
            "snapshots",
            SNAPSHOT + ".json"),
        Files.createDirectories(root.resolve(".ae/snapshots")).resolve(SNAPSHOT + ".json"));
    if (missingPack)
      Files.copy(
          Path.of(
              System.getProperty("assembly.fixtureRoot"),
              "snapshot-store",
              "registry-vanilla-physics",
              ".ae",
              "registry",
              REGISTRY + ".json"),
          Files.createDirectories(root.resolve(".ae/registry")).resolve(REGISTRY + ".json"));
    return new EditorInputs(
        Optional.of(new DigestPrefix(SNAPSHOT)),
        missingPack ? Optional.of(new DigestPrefix(REGISTRY)) : Optional.empty());
  }

  private static JsonObject withoutPack(JsonObject checkpoint, String packPath) throws IOException {
    assertTrue(WorkerSolve.capture(checkpoint).isPresent());
    var outer = new LinkedHashMap<>(checkpoint.members());
    var registered = new LinkedHashMap<>(((JsonObject) outer.get("registeredLoad")).members());
    var jars = new LinkedHashMap<>(((JsonObject) registered.get("jars")).members());
    assertTrue(jars.remove(packPath) != null, packPath);
    registered.put("jars", new JsonObject(jars));
    outer.put("registeredLoad", new JsonObject(registered));
    return new JsonObject(outer);
  }

  private static void runJobStart(
      Path root,
      WorkerTools tools,
      ChildChannel channel,
      JsonObject request,
      Delivery.Retained retained)
      throws Exception {
    try (var executor = new JobTestExecutor()) {
      var jobs = new WorkerJobs(root, tools, executor);
      jobs.handle(channel, request, retained);
      executor.awaitIdle();
    }
  }

  private void world(String name) throws Exception {
    String[] fields =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(FIXTURE_FIELD_COUNT, fields.length);
    assertEquals("world", fields[0]);
    Path worldSite = Files.createDirectory(site.resolve(name));
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(worldSite, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        worldSite.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    Files.writeString(
        worldSite.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 79, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(worldSite.resolve("track.ae"), "transport track {}\n");
    EditorInputs inputs = EditorInputs.NONE;
    if (fields[1].equals("selected")) {
      String snapshot =
          Files.readString(
              Path.of(
                  System.getProperty("assembly.fixtureRoot"),
                  "tiled-snapshots",
                  "pool",
                  "snapshots",
                  "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae.json"));
      if (fields[2].equals("air")) {
        snapshot =
            snapshot
                .replace("\"min_y\":0", "\"min_y\":64")
                .replace(
                    "\"chunk\":[0,-1],\"palette\":[{\"block\":\"minecraft:stone\",\"properties\":{}},{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[0,256,1,3840]",
                    "\"chunk\":[0,-1],\"palette\":[{\"block\":\"minecraft:stone\",\"properties\":{}},{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[0,1,1,4095]");
      }
      byte[] bytes = snapshot.getBytes(StandardCharsets.UTF_8);
      String digest = Fingerprint.of(bytes).digits();
      Files.write(
          Files.createDirectories(worldSite.resolve(".ae/snapshots")).resolve(digest + ".json"),
          bytes);
      String registry = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
      Files.copy(
          Path.of(
              System.getProperty("assembly.fixtureRoot"),
              "snapshot-store",
              "registry-vanilla-physics",
              ".ae",
              "registry",
              registry + ".json"),
          Files.createDirectories(worldSite.resolve(".ae/registry")).resolve(registry + ".json"));
      inputs =
          new EditorInputs(
              Optional.of(new DigestPrefix(digest)), Optional.of(new DigestPrefix(registry)));
    }
    var problem =
        WorkerSolve.prepare(
                WorkerListFixtures.checkpoint(worldSite, inputs), "track", new Name("route"))
            .orElseThrow()
            .problem();
    if (fields[3].startsWith("Unknown cell")) {
      assertEquals(
          fields[3],
          assertThrows(
                  IllegalStateException.class,
                  () -> problem.world().block(KNOWN_BLOCK_X, KNOWN_BLOCK_Y, KNOWN_BLOCK_Z))
              .getMessage());
    } else {
      assertEquals(fields[3], problem.world().block(KNOWN_BLOCK_X, KNOWN_BLOCK_Y, KNOWN_BLOCK_Z));
    }
  }

  @Test
  void missingCapturePrecedesOpenSession() throws Exception {
    String[] fields = fixtureFields("missing-before-session");
    assertEquals(List.of("start", "session", "missing", "content_modified"), List.of(fields));
    Path marker = site.resolve("tool-called");
    System.setProperty("assembly.observedToolMarker", marker.toString());
    var mapping = WorkerListFixtures.install(site, WorkerListFixtures.Variant.OBSERVED);
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 uses = [\"fixture.earthworks\"] dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [15, 15, 15] } }");
    Files.writeString(site.resolve("bank.ae"), "bank bank1 { width = 41 }\n");
    var checkpoint = WorkerListFixtures.checkpoint(site);
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.earthworks"),
            List.of(),
            Optional.of(checkpoint),
            INITIAL_LOAD_ID,
            TransportJobSite.current(site));
    var retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    checkScratchSession(tools, channel, retained);
    output.reset();
    tools.handle(channel, beginBankTool(2), retained);
    assertTrue(tools.openSession().isPresent());
    assertTrue(Files.exists(marker));
    Files.delete(marker);
    output.reset();
    runJobStart(
        site,
        tools,
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.earthworks\",\"solver\":\"route\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        MISSING_CAPTURE);
    assertRefusal(output, fields[3]);
    assertTrue(Files.notExists(site.resolve(".ae/jobs")));

    String missingToolRefusal = toolCaptureRefusal("tool-missing-first", "session");
    var session = tools.openSession();
    output.reset();
    tools.handle(channel, beginBankTool(JOB_MESSAGE_ID), MISSING_CAPTURE);
    assertRefusal(output, missingToolRefusal);
    assertEquals(session, tools.openSession());
    assertTrue(Files.notExists(marker));

    checkLegacyToolRefusal(retained, channel, output, marker);
  }

  private static void checkScratchSession(
      WorkerTools tools, ChildChannel channel, Delivery.Retained retained) throws IOException {
    assertEquals(
        List.of("tool", "scratch", "none", "missing", "callback"),
        List.of(fixtureFields("scratch-no-element")));
    tools.handle(
        channel,
        json(
            "{\"id\":3,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"path\":\"bank.ae\",\"kind\":\"bank\",\"name\":\"bank2\"}}"),
        retained);
    var scratchSession = tools.openSession().orElseThrow();
    tools.handle(
        channel,
        json(
            "{\"id\":4,\"method\":\"ae/tool/cancel\",\"params\":{\"session\":\""
                + scratchSession
                + "\"}}"),
        retained);
    assertTrue(tools.openSession().isEmpty());
  }

  private void checkLegacyToolRefusal(
      Delivery.Retained retained, ChildChannel channel, ByteArrayOutputStream output, Path marker)
      throws Exception {
    String expected = toolCaptureRefusal("tool-legacy", "none");
    var load = retained.load().orElseThrow();
    var checkpoint = load.checkpoint().orElseThrow();
    var legacy = new LinkedHashMap<>(checkpoint.members());
    legacy.remove("authoring");
    var legacyLoad =
        new Delivery.Load(
            load.fingerprints(),
            load.uses(),
            load.kinds(),
            Optional.of(new JsonObject(legacy)),
            load.sessions(),
            load.current());
    var freshTools = new WorkerTools(site, new WorkerLists(site));
    output.reset();
    freshTools.handle(
        channel,
        beginBankTool(JOB_MESSAGE_ID),
        new Delivery.Retained(retained.snapshot(), false, Optional.of(legacyLoad)));
    assertRefusal(output, expected);
    assertTrue(freshTools.openSession().isEmpty());
    assertTrue(Files.notExists(marker));
  }

  private static String[] fixtureFields(String name) throws IOException {
    return Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
        .trim()
        .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
  }

  private static String toolCaptureRefusal(String fixture, String condition) throws IOException {
    String[] fields = fixtureFields(fixture);
    assertEquals(
        List.of("tool", "begin", condition, "missing"),
        List.of(fields).subList(FIRST_FIXTURE_FIELD_INDEX, FIRST_TOOL_FIXTURE_FIELD_COUNT),
        fixture);
    return fields[4].split(",", KEEP_TRAILING_EMPTY_FIELDS)[0];
  }

  private static JsonObject beginBankTool(int id) {
    return json(
        """
        {"id":%d,"method":"ae/tool/begin","params":{
          "component":"fixture.earthworks","tool":"zeta",
          "target":{"path":"bank.ae","start":{"line":0,"character":0}}
        }}
        """
            .formatted(id));
  }

  private void toolRefusal(String name) throws Exception {
    String[] fields =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(INPUT_CASE_FIELD_COUNT, fields.length);
    assertEquals("tool", fields[0]);
    assertEquals("begin", fields[1]);
    assertEquals("missing", fields[3]);
    String params =
        fields[2].equals("params")
            ? "{}"
            : "{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}";
    var retained =
        new Delivery.Retained(
            Optional.of("snapshot"), fields[2].equals("blocked"), Optional.empty());
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    tools.handle(
        channel,
        json("{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":" + params + "}"),
        retained);
    assertRefusal(output, fields[4]);
    assertTrue(Files.notExists(site.resolve("bank.ae")));
    assertTrue(tools.openSession().isEmpty());
  }

  private static void assertRefusal(ByteArrayOutputStream output, String observation)
      throws Exception {
    var response = JobRecords.message(output.toByteArray(), JOB_MESSAGE_ID);
    String expected =
        switch (observation) {
          case "content_modified" -> "Content modified";
          case "compile_stopped" -> "Compile stopped";
          case "invalid_params" -> "Invalid params";
          default -> throw new IllegalArgumentException(observation);
        };
    var error = (JsonObject) response.members().get("error");
    assertEquals(
        json("{\"message\":\"" + expected + "\"}").members().get("message"),
        error.members().get("message"));
    assertEquals(
        new JsonInteger(
            switch (observation) {
              case "content_modified" -> -32801;
              case "compile_stopped" -> -32803;
              case "invalid_params" -> -32602;
              default -> throw new IllegalArgumentException(observation);
            }),
        error.members().get("code"));
  }

  private static JsonObject json(String source) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(source.getBytes(StandardCharsets.UTF_8)))
            .value();
  }
}
