package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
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
  private static final int PROTOCOL_VERSION = 1;
  private static final int JOB_START_MESSAGE_ID = 1;
  private static final int CONTENT_MODIFIED_ERROR_CODE = -32801;
  private static final int FIRST_FRAME_ID = 0;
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
    Path root = Files.createDirectory(site.resolve(name));
    String[] fixture =
        Files.readString(TransportJobSite.FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals("recovery", fixture[0]);
    assertEquals("a", fixture[1]);
    var original = TransportJobSite.install(root, WorkerListFixtures.Variant.SOLVE);
    original.writeTrackSite("transport track {}\n");
    JsonObject first = WorkerListFixtures.checkpoint(root);
    assertTrue(WorkerSolve.capture(first).isPresent());
    TransportJobSite.install(root, WorkerListFixtures.Variant.CHANGED);
    JsonObject second = WorkerListFixtures.checkpoint(root);
    assertTrue(WorkerSolve.capture(second).isPresent());
    assertFalse(first.members().get("id").equals(second.members().get("id")));
    var checkpoint = recoveryCheckpoint(first, second, fixture[2]);
    var retained = original.retained(TransportJobSite.snapshot(first), checkpoint);
    try (var job = original.worker(retained, "route", "track")) {
      job.start(JOB_START_MESSAGE_ID);
      job.awaitIdle();
      checkRecoveredStart(root, job, fixture[3]);
    }
  }

  private static JsonObject recoveryCheckpoint(JsonObject first, JsonObject second, String kind) {
    var transferred = new LinkedHashMap<>(first.members());
    switch (kind) {
      case "a" -> {}
      case "b" -> transferred.put("registeredLoad", second.members().get("registeredLoad"));
      case "legacy" -> transferred.remove("registeredLoad");
      case "malformed" -> {
        transferred.put("id", new JsonInteger(MALFORMED_CHECKPOINT_ID));
        transferred.put("registeredLoad", new JsonInteger(NO_REGISTERED_LOAD));
      }
      default -> throw new IllegalArgumentException(kind);
    }
    return TransportJobSite.transfer(new JsonObject(transferred));
  }

  private static void checkRecoveredStart(Path root, TransportJobSite.Job job, String expected)
      throws Exception {
    var response = job.message(JOB_START_MESSAGE_ID);
    if (expected.equals("start")) {
      assertTrue(response.members().containsKey("result"));
      assertEquals(List.of(job.id()), job.registered());
      return;
    }
    assertEquals("content_modified", expected);
    var error = (JsonObject) response.members().get("error");
    assertEquals(new JsonInteger(CONTENT_MODIFIED_ERROR_CODE), error.members().get("code"));
    assertEquals(new JsonString("Content modified"), error.members().get("message"));
    assertTrue(job.registered().isEmpty());
    assertTrue(Files.notExists(root.resolve(".ae/jobs")));
    assertTrue(Files.notExists(root.resolve("solve-waiting")));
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
