package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Exercises transferred captures through the worker that starts a solve.
class JobsCapturedConformanceTest {
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int FIRST_RECOVERY_INDEX = 0;
  private static final int FIRST_RECOVERY_PAIR_END = 2;
  private static final int SECOND_RECOVERY_PAIR_START = 2;
  private static final int ALL_RECOVERIES_END = 4;
  private static final int MALFORMED_CHECKPOINT_ID = 7;
  private static final int NO_REGISTERED_LOAD = 0;
  private static final int INITIAL_LOAD_ID = 0;
  private static final int INITIAL_LOAD_VERSION = 1;
  private static final int PROTOCOL_VERSION = 1;
  private static final int PIPE_BUFFER_SIZE = 8192;
  private static final int WORKER_TIMEOUT_SECONDS = 30;
  private static final int JOB_START_MESSAGE_ID = 1;
  private static final int CONTENT_MODIFIED_ERROR_CODE = -32801;
  private static final int FIRST_FRAME_ID = 0;
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  private static final List<String> RECOVERY =
      List.of("recovery-complete", "recovery-mismatch", "recovery-legacy", "recovery-malformed");

  @TempDir Path site;

  @TestFactory
  Stream<DynamicTest> recoveryPair() {
    assertFalse(RECOVERY.isEmpty());
    return RECOVERY.subList(FIRST_RECOVERY_INDEX, FIRST_RECOVERY_PAIR_END).stream()
        .map(name -> dynamicTest(name, () -> recovery(name)));
  }

  @TestFactory
  Stream<DynamicTest> recoveryRefusals() {
    return RECOVERY.subList(SECOND_RECOVERY_PAIR_START, ALL_RECOVERIES_END).stream()
        .map(name -> dynamicTest(name, () -> recovery(name)));
  }

  private void recovery(String name) throws Exception {
    Path site = Files.createDirectory(this.site.resolve(name));
    String[] fixture =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals("recovery", fixture[0]);
    assertEquals("a", fixture[1]);
    var mapping = new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    writeLock(site, mapping);
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    JsonObject first = WorkerListFixtures.checkpoint(site);
    assertTrue(WorkerSolve.capture(first).isPresent());
    String snapshot = ((JsonString) first.members().get("id")).value();

    var secondMapping =
        new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.CHANGED));
    secondMapping.remove("fixture.roads");
    writeLock(site, secondMapping);
    JsonObject second = WorkerListFixtures.checkpoint(site);
    assertTrue(WorkerSolve.capture(second).isPresent());
    assertFalse(first.members().get("id").equals(second.members().get("id")));
    var transferred = new LinkedHashMap<>(first.members());
    switch (fixture[2]) {
      case "a" -> {}
      case "b" -> transferred.put("registeredLoad", second.members().get("registeredLoad"));
      case "legacy" -> transferred.remove("registeredLoad");
      case "malformed" -> {
        transferred.put("id", new JsonInteger(MALFORMED_CHECKPOINT_ID));
        transferred.put("registeredLoad", new JsonInteger(NO_REGISTERED_LOAD));
      }
      default -> throw new IllegalArgumentException(fixture[2]);
    }
    JsonObject checkpoint = json(CanonicalJson.write(new JsonObject(transferred)));
    var current =
        new Delivery.Current(
            json(
                ("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}")
                    .getBytes(StandardCharsets.UTF_8)),
            List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(checkpoint),
            INITIAL_LOAD_ID,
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
                        new JsonString("track"),
                        "snapshot",
                        new JsonString(snapshot),
                        "serve",
                        new JsonInteger(PROTOCOL_VERSION))))
            .digits();
    var output = new ByteArrayOutputStream();
    var input = new PipedInputStream(PIPE_BUFFER_SIZE);
    var front = new PipedOutputStream(input);
    front.write(ack(job));
    front.flush();
    var channel = new ChildChannel(input, output);
    try (front;
        var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"
                  .getBytes(StandardCharsets.UTF_8)),
          retained);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
    var response = JobRecords.message(output.toByteArray(), JOB_START_MESSAGE_ID);
    if (fixture[3].equals("start")) {
      assertTrue(response.members().containsKey("result"));
      assertEquals(List.of(job), JobRecords.registered(output.toByteArray()));
    } else {
      assertEquals("content_modified", fixture[3]);
      var error = (JsonObject) response.members().get("error");
      assertEquals(new JsonInteger(CONTENT_MODIFIED_ERROR_CODE), error.members().get("code"));
      assertEquals(new JsonString("Content modified"), error.members().get("message"));
      assertTrue(JobRecords.registered(output.toByteArray()).isEmpty());
      assertTrue(Files.notExists(site.resolve(".ae/jobs")));
      assertTrue(Files.notExists(site.resolve("solve-waiting")));
    }
  }

  private static void writeLock(Path site, Map<String, String> mapping) throws Exception {
    var components = new LinkedHashMap<String, JsonValue>();
    mapping.forEach((name, digest) -> components.put(name, new JsonString(digest)));
    Files.write(
        site.resolve("ae.lock"),
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components",
                    new JsonObject(components),
                    "libraries",
                    new JsonObject(Map.of())))));
  }

  private static JsonObject json(byte[] bytes) {
    return (JsonObject) ((ReadResult.Accepted) CanonicalJson.readValue(bytes)).value();
  }

  static byte[] ack(String job) throws Exception {
    var events =
        List.of(
            event("object"),
            event("key"),
            text("job"),
            event("end"),
            event("string"),
            text(job),
            event("end"),
            event("key"),
            text("kind"),
            event("end"),
            event("string"),
            text("job_ack"),
            event("end"),
            event("end"));
    var output = new ByteArrayOutputStream();
    for (int i = 0; i < events.size(); i++) {
      var fields = new LinkedHashMap<>(events.get(i).members());
      fields.put("version", new JsonInteger(PROTOCOL_VERSION));
      fields.put("id", new JsonInteger(FIRST_FRAME_ID));
      fields.put("ordinal", new JsonInteger(i));
      frame(output, new JsonObject(fields));
    }
    frame(
        output,
        new JsonObject(
            Map.of(
                "version",
                new JsonInteger(PROTOCOL_VERSION),
                "id",
                new JsonInteger(FIRST_FRAME_ID),
                "count",
                new JsonInteger(events.size()))));
    return output.toByteArray();
  }

  private static JsonObject event(String name) {
    return new JsonObject(Map.of("event", new JsonString(name)));
  }

  private static JsonObject text(String value) {
    return new JsonObject(Map.of("event", new JsonString("text"), "data", new JsonString(value)));
  }

  private static void frame(ByteArrayOutputStream output, JsonObject value) throws Exception {
    byte[] bytes = CanonicalJson.write(value);
    output.write(
        ("Ae-Frame: control\r\nContent-Length: " + bytes.length + "\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII));
    output.write(bytes);
  }
}
