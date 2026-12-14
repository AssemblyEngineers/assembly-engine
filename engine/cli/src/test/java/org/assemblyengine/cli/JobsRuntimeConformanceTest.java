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
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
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
    try (var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
      jobs.handle(channel, request, retained);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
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
    Path fixture =
        Path.of(System.getProperty("assembly.fixtureRoot"), "stranded", name, "case.txt");
    List<String> lines =
        Files.readAllLines(fixture).stream().filter(line -> !line.startsWith("#")).toList();
    assertEquals(EXPECTED_LOG_LINE_COUNT, lines.size());
    boolean missingPack = lines.getFirst().equals("missing-pack");
    assertTrue(missingPack || lines.getFirst().equals("missing-registry"));
    String[] expected = lines.getLast().split(" ", MAXIMUM_STATUS_FIELDS);
    assertEquals("start-error", expected[0]);
    Path startSite = Files.createDirectory(site.resolve(name));
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(startSite, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    String packPath = "";
    if (missingPack) {
      String pack = WorkerListFixtures.installPhysics(startSite);
      mapping.put("fixture.physics", pack);
      packPath = ".ae/components/" + pack.substring(COMPONENT_DIGEST_PREFIX_LENGTH) + ".jar";
    }
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        startSite.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    String uses =
        missingPack ? "\"fixture.transport\",\"fixture.physics\"" : "\"fixture.transport\"";
    Files.writeString(
        startSite.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = ["
            + uses
            + "] }");
    Files.writeString(startSite.resolve("track.ae"), "transport track {}\n");
    String snapshot = "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "tiled-snapshots",
            "pool",
            "snapshots",
            snapshot + ".json"),
        Files.createDirectories(startSite.resolve(".ae/snapshots")).resolve(snapshot + ".json"));
    String registry = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
    if (missingPack)
      Files.copy(
          Path.of(
              System.getProperty("assembly.fixtureRoot"),
              "snapshot-store",
              "registry-vanilla-physics",
              ".ae",
              "registry",
              registry + ".json"),
          Files.createDirectories(startSite.resolve(".ae/registry")).resolve(registry + ".json"));
    var inputs =
        new EditorInputs(
            Optional.of(new DigestPrefix(snapshot)),
            missingPack ? Optional.of(new DigestPrefix(registry)) : Optional.empty());
    var checkpoint = WorkerListFixtures.checkpoint(startSite, inputs);
    if (missingPack) {
      assertTrue(WorkerSolve.capture(checkpoint).isPresent());
      var outer = new LinkedHashMap<>(checkpoint.members());
      var registered = new LinkedHashMap<>(((JsonObject) outer.get("registeredLoad")).members());
      var jars = new LinkedHashMap<>(((JsonObject) registered.get("jars")).members());
      assertTrue(jars.remove(packPath) != null);
      registered.put("jars", new JsonObject(jars));
      outer.put("registeredLoad", new JsonObject(registered));
      checkpoint = new JsonObject(outer);
    }
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + startSite.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(checkpoint),
            INITIAL_LOAD_ID,
            current);
    var retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var jobs =
          new WorkerJobs(
              startSite, new WorkerTools(startSite, new WorkerLists(startSite)), executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
    var error =
        (JsonObject)
            JobRecords.message(output.toByteArray(), JOB_MESSAGE_ID).members().get("error");
    assertEquals(new JsonInteger(Integer.parseInt(expected[1])), error.members().get("code"));
    assertEquals(
        json("{\"message\":\"" + expected[2] + "\"}").members().get("message"),
        error.members().get("message"));
    assertTrue(Files.notExists(startSite.resolve(".ae/jobs")));
    assertTrue(Files.notExists(startSite.resolve("solve-waiting")));
    assertTrue(JobRecords.registered(output.toByteArray()).isEmpty());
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
    String[] fields =
        Files.readString(FIXTURES.resolve("missing-before-session/case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(List.of("start", "session", "missing", "content_modified"), List.of(fields));
    Path marker = site.resolve("tool-called");
    System.setProperty("assembly.observedToolMarker", marker.toString());
    var mapping = WorkerListFixtures.install(site, WorkerListFixtures.Variant.OBSERVED);
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 uses = [\"fixture.earthworks\"] dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [15, 15, 15] } }");
    Files.writeString(site.resolve("bank.ae"), "bank bank1 { width = 41 }\n");
    var checkpoint = WorkerListFixtures.checkpoint(site);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint),
            INITIAL_LOAD_ID,
            current);
    var retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    String[] scratchCase =
        Files.readString(FIXTURES.resolve("scratch-no-element/case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(List.of("tool", "scratch", "none", "missing", "callback"), List.of(scratchCase));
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
    output.reset();
    tools.handle(
        channel,
        json(
            "{\"id\":2,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    assertTrue(tools.openSession().isPresent());
    assertTrue(Files.exists(marker));
    Files.delete(marker);
    output.reset();
    try (var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, tools, executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.earthworks\",\"solver\":\"route\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          new Delivery.Retained(Optional.of("snapshot"), false, Optional.empty()));
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
    assertRefusal(output, fields[3]);
    assertTrue(Files.notExists(site.resolve(".ae/jobs")));

    String[] toolCase =
        Files.readString(FIXTURES.resolve("tool-missing-first/case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(
        List.of("tool", "begin", "session", "missing"),
        List.of(toolCase).subList(FIRST_FIXTURE_FIELD_INDEX, FIRST_TOOL_FIXTURE_FIELD_COUNT));
    var session = tools.openSession();
    output.reset();
    tools.handle(
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        new Delivery.Retained(Optional.of("snapshot"), false, Optional.empty()));
    assertRefusal(output, toolCase[4].split(",", KEEP_TRAILING_EMPTY_FIELDS)[0]);
    assertEquals(session, tools.openSession());
    assertTrue(Files.notExists(marker));

    String[] legacyCase =
        Files.readString(FIXTURES.resolve("tool-legacy/case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(
        List.of("tool", "begin", "none", "missing"),
        List.of(legacyCase).subList(FIRST_FIXTURE_FIELD_INDEX, FIRST_TOOL_FIXTURE_FIELD_COUNT));
    var legacy = new LinkedHashMap<>(checkpoint.members());
    legacy.remove("authoring");
    var legacyLoad =
        new Delivery.Load(
            mapping,
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(new JsonObject(legacy)),
            0,
            current);
    var freshTools = new WorkerTools(site, new WorkerLists(site));
    output.reset();
    freshTools.handle(
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(legacyLoad)));
    assertRefusal(output, legacyCase[4].split(",", KEEP_TRAILING_EMPTY_FIELDS)[0]);
    assertTrue(freshTools.openSession().isEmpty());
    assertTrue(Files.notExists(marker));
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
