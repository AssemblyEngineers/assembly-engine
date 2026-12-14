package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// Applies actual accepted job edits and checks the file from a fresh planner.
class JobsAcceptanceConformanceTest {
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int INITIAL_RETAINED_LOAD_ID = 0;
  private static final int INITIAL_LOAD_VERSION = 1;
  private static final int PROTOCOL_VERSION = 1;
  private static final int PIPE_BUFFER_SIZE = 8192;
  private static final int WORKER_TIMEOUT_SECONDS = 30;
  private static final int JOB_START_RESPONSE_ID = 2;
  private static final int SUCCESS_EXIT_CODE = 0;
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  private static final String SNAPSHOT =
      "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final List<String> CASES =
      List.of("accept-order", "accept-collision", "accepted-restart");
  @TempDir Path site;

  @AfterEach
  void clearSolver() {
    System.clearProperty("assembly.solveFixtureResult");
  }

  @TestFactory
  Stream<DynamicTest> acceptance() {
    return CASES.stream().map(name -> dynamicTest(name, () -> accept(name)));
  }

  private void accept(String name) throws Exception {
    String[] fixture =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    boolean collision = name.equals("accept-collision");
    boolean restart = name.equals("accepted-restart");
    if (collision)
      assertEquals(
          List.of("collision", "ff", "expected_absent", "ff,refuse,discard"), List.of(fixture));
    else if (restart)
      assertEquals(
          List.of("restart", "valid", "a", "replace,discard,restart", "accept", "payload"),
          List.of(fixture));
    else {
      assertEquals(
          List.of("result", "valid", "rail", "answer", "replace:data/solved/rail.answer,discard"),
          List.of(fixture));
    }
    Path root = Files.createDirectory(site.resolve(name));
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(root, WorkerListFixtures.Variant.ACCEPTANCE));
    mapping.remove("fixture.roads");
    var components = new TreeMap<String, JsonValue>();
    mapping.forEach((key, value) -> components.put(key, new JsonString(value)));
    Files.write(
        root.resolve("ae.lock"),
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components",
                    new JsonObject(components),
                    "libraries",
                    new JsonObject(Map.of())))));
    Files.writeString(
        root.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Path design = root.resolve("track.ae");
    Files.writeString(design, "transport rail { width = 7 }\n");
    Files.createDirectories(root.resolve("data"));
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "tiled-snapshots",
            "pool",
            "snapshots",
            SNAPSHOT + ".json"),
        Files.createDirectories(root.resolve(".ae/snapshots")).resolve(SNAPSHOT + ".json"));
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            REGISTRY + ".json"),
        Files.createDirectories(root.resolve(".ae/registry")).resolve(REGISTRY + ".json"));
    var checkpoint =
        WorkerListFixtures.checkpoint(
            root,
            new EditorInputs(
                Optional.of(new DigestPrefix(SNAPSHOT)), Optional.of(new DigestPrefix(REGISTRY))));
    assertTrue(WorkerSolve.capture(checkpoint).isPresent());
    String snapshot = ((JsonString) checkpoint.members().get("id")).value();
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + root.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(checkpoint),
            INITIAL_RETAINED_LOAD_ID,
            current,
            INITIAL_LOAD_VERSION);
    var retained = new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
    String job =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "component",
                        new JsonString("fixture.transport"),
                        "solver",
                        new JsonString("route"),
                        "element",
                        new JsonString("rail"),
                        "snapshot",
                        new JsonString(snapshot),
                        "serve",
                        new JsonInteger(PROTOCOL_VERSION))))
            .digits();
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    var input = new PipedInputStream(PIPE_BUFFER_SIZE);
    var front = new PipedOutputStream(input);
    front.write(JobsCapturedConformanceTest.ack(job));
    front.flush();
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(input, output);
    try (front;
        var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(root, new WorkerTools(root, new WorkerLists(root)), executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      assertEquals(List.of(job), JobRecords.registered(output.toByteArray()));
      jobs.handle(
          channel,
          json("{\"id\":2,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      var result = JobRecords.response(output.toByteArray(), JOB_START_RESPONSE_ID);
      assertEquals(new JsonString("done"), result.members().get("outcome"));
      var changes =
          ((JsonArray) ((JsonObject) result.members().get("edit")).members().get("documentChanges"))
              .elements();
      assertEquals(1, changes.size());
      var offer = (JsonObject) changes.getFirst();
      assertEquals(new JsonString("solvedFile"), offer.members().get("kind"));
      Path source = Path.of(URI.create(((JsonString) offer.members().get("oldUri")).value()));
      Path destination = Path.of(URI.create(((JsonString) offer.members().get("newUri")).value()));
      assertEquals(root.resolve(".ae/jobs/" + job + "/solution"), source);
      assertEquals(root.resolve("data/solved/rail.answer"), destination);

      byte[] envelope = Files.readAllBytes(source);
      assertEquals(new JsonString(design.toUri().toString()), offer.members().get("designUri"));
      assertEquals(org.assemblyengine.canonical.json.JsonNull.NULL, offer.members().get("version"));
      assertEquals(
          new JsonString(Fingerprint.of(Files.readAllBytes(design)).text()),
          offer.members().get("designFingerprint"));
      assertEquals(
          new JsonString(Fingerprint.of(envelope).text()),
          offer.members().get("solutionFingerprint"));
      assertEquals(
          org.assemblyengine.canonical.json.JsonNull.NULL,
          offer.members().get("previousFingerprint"));
      assertTrue(Files.notExists(destination.getParent()), "offering must not publish solved data");

      Files.createDirectory(destination.getParent());
      if (collision) Files.write(destination, new byte[] {(byte) 0xff});
      else Files.copy(source, destination);
      assertEquals("transport rail { width = 7 }\n", Files.readString(design));
      jobs.handle(
          channel,
          json("{\"id\":3,\"method\":\"ae/job/discard\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      assertTrue(Files.notExists(root.resolve(".ae/jobs/" + job)));
      assertArrayEquals(
          collision ? new byte[] {(byte) 0xff} : envelope, Files.readAllBytes(destination));
      if (restart) planAccepted(root, destination);
    }
  }

  private static void planAccepted(Path root, Path destination) throws Exception {
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    int code =
        Ae.run(
            List.of("--json", "plan", "--snapshot", SNAPSHOT, "--registry", REGISTRY),
            root,
            InputStream.nullInputStream(),
            new Ae.Output(new PrintStream(stdout), new PrintStream(stderr), Ansi.OFF));
    assertEquals(
        SUCCESS_EXIT_CODE,
        code,
        stderr.toString(StandardCharsets.UTF_8) + stdout.toString(StandardCharsets.UTF_8));
    assertFalse(stdout.toString(StandardCharsets.UTF_8).contains("AE3005"));
    assertTrue(Files.exists(destination));
    var checkpoint =
        WorkerListFixtures.checkpoint(
            root,
            new EditorInputs(
                Optional.of(new DigestPrefix(SNAPSHOT)), Optional.of(new DigestPrefix(REGISTRY))));
    var problem =
        WorkerSolve.prepare(checkpoint, "rail", new Name("route")).orElseThrow().problem();
    var bytes = problem.element().dataFile(new Name("answer"));
    byte[] payload = new byte[bytes.remaining()];
    bytes.get(payload);
    assertArrayEquals(new byte[] {1, 2, 3}, payload);
  }

  private static JsonObject json(String text) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
            .value();
  }
}
