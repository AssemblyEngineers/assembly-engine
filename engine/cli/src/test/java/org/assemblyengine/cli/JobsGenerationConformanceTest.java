package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Checks solver name access against captured component generations.
class JobsGenerationConformanceTest {
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int FIRST_FIXTURE_FIELD_INDEX = 0;
  private static final int FIXTURE_HEADER_FIELD_COUNT = 4;
  private static final int INITIAL_LOAD_ID = 0;
  private static final int INITIAL_LOAD_VERSION = 1;
  private static final int PROTOCOL_VERSION = 1;
  private static final int WAIT_TIMEOUT_SECONDS = 30;
  private static final int POLL_INTERVAL_MILLIS = 10;
  private static final int TOOL_BEGIN_MESSAGE_ID = 1;
  private static final int JOB_START_RESPONSE_ID = 2;
  private static final int PIPE_BUFFER_SIZE = 8192;

  /// The compile outcome after the captured tool is accepted.
  private enum CompileOutcome {
    SUCCEEDS,
    FAILS
  }

  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  private static final List<String> NAMED =
      List.of("named-absent", "named-cells", "named-unrelated", "named-extension");

  @TempDir Path site;

  @AfterEach
  void clearCallbackPath() {
    System.clearProperty("assembly.generationCallback");
    System.clearProperty("assembly.generationHold");
  }

  @Test
  void toolRetainsCapturedFilesAndDigests() throws Exception {
    callback("tool-captured", CompileOutcome.SUCCEEDS);
  }

  @Test
  void acceptedToolSurvivesLaterFailedCompile() throws Exception {
    callback("tool-failed-compile", CompileOutcome.FAILS);
  }

  private void callback(String name, CompileOutcome compileOutcome) throws Exception {
    String[] fields =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(
        List.of(
            "callback",
            "a",
            "b",
            compileOutcome == CompileOutcome.FAILS ? "failed_compile" : "paths"),
        List.of(fields).subList(FIRST_FIXTURE_FIELD_INDEX, FIXTURE_HEADER_FIELD_COUNT));
    List<String> first = Files.readAllLines(FIXTURES.resolve("base/a.callback"));
    List<String> second = Files.readAllLines(FIXTURES.resolve("base/b.callback"));
    assertEquals(first.getFirst(), fields[4].split(",", KEEP_TRAILING_EMPTY_FIELDS)[0]);
    byte[] own = HexFormat.of().parseHex(first.getFirst());
    byte[] replacement = HexFormat.of().parseHex(second.getFirst());
    byte[] named = generationData("a");
    Path root = Files.createDirectory(site.resolve(name));
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(root, WorkerListFixtures.Variant.GENERATION));
    mapping.remove("fixture.roads");
    Files.writeString(root.resolve("ae.lock"), lock(mapping));
    Files.writeString(
        root.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(
        root.resolve("track.ae"),
        "transport rail { width = 1 raw = \"own.bin\" dependency = bridge }\ntransport bridge { length = 4 raw = \"named.bin\" }\n");
    Files.write(Files.createDirectories(root.resolve("data")).resolve("own.bin"), own);
    Files.write(root.resolve("data/named.bin"), named);
    FailedCompileFixture producer =
        compileOutcome == CompileOutcome.FAILS ? new FailedCompileFixture(root) : null;
    var checkpoint = producer != null ? producer.initial() : WorkerListFixtures.checkpoint(root);
    var capture = WorkerSolve.capture(checkpoint).orElseThrow();
    var element =
        capture.binding().facts().elements().stream()
            .filter(value -> value.name().equals("rail"))
            .findFirst()
            .orElseThrow();
    assertTrue(WorkerBinding.element(capture.binding(), element).isPresent());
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
            INITIAL_LOAD_ID,
            current,
            INITIAL_LOAD_VERSION);
    var retained = new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
    Path observed = root.resolve("callback-observed");
    System.setProperty("assembly.generationCallback", observed.toString());

    var output = new ByteArrayOutputStream();
    var tools = new WorkerTools(root, new WorkerLists(root));
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var request =
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.transport\",\"tool\":\"inspect\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
    Path hold = root.resolve("generation-hold");
    if (compileOutcome == CompileOutcome.FAILS) {
      Files.writeString(hold, "hold");
      System.setProperty("assembly.generationHold", hold.toString());
    } else {
      Files.write(root.resolve("data/own.bin"), replacement);
      Files.write(root.resolve("data/named.bin"), generationData("b"));
    }
    var callback =
        CompletableFuture.runAsync(() -> {
          try {
            tools.handle(channel, request, retained);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        });
    try {
      if (compileOutcome == CompileOutcome.FAILS) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_TIMEOUT_SECONDS);
        while (Files.notExists(root.resolve("generation-waiting")) && System.nanoTime() < deadline)
          Thread.sleep(POLL_INTERVAL_MILLIS);
        assertTrue(Files.exists(root.resolve("generation-waiting")));
      }
      if (producer != null) {
        Files.write(root.resolve("data/own.bin"), replacement);
        Files.write(root.resolve("data/named.bin"), generationData("b"));
        producer.fail(root.resolve("broken.ae"));
      }
      Files.deleteIfExists(hold);
    } finally {
      Files.deleteIfExists(hold);
      try {
        callback.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } finally {
        if (producer != null) producer.finish();
      }
    }

    assertTrue(
        JobRecords.message(output.toByteArray(), TOOL_BEGIN_MESSAGE_ID)
            .members()
            .containsKey("result"));
    String ownDigest =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "members",
                        new JsonObject(
                            Map.of(
                                "width",
                                new JsonString("  width = 1\n"),
                                "dependency",
                                new JsonString("  dependency = bridge\n"))))))
            .digits();
    String namedDigest =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "members",
                        new JsonObject(Map.of("length", new JsonString("  length = 4\n"))),
                        "data_files",
                        new JsonObject(
                            Map.of("raw", new JsonString(Fingerprint.of(named).text()))))))
            .digits();
    assertEquals(List.of(first.getFirst(), ownDigest, namedDigest), Files.readAllLines(observed));
  }

  @TestFactory
  Stream<DynamicTest> namedTargets() {
    return NAMED.stream().map(name -> dynamicTest(name, () -> named(name)));
  }

  private void named(String name) throws Exception {
    String[] fields =
        Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals("named", fields[0]);
    Path root = Files.createDirectory(site.resolve(name));
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(root, WorkerListFixtures.Variant.GENERATION));
    mapping.remove("fixture.roads");
    Files.writeString(root.resolve("ae.lock"), lock(mapping));
    Files.writeString(
        root.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    String target = fields[1].equals("direct") ? "bridge" : "other";
    String bridge =
        switch (fields[2]) {
          case "absent" -> "";
          case "cells" ->
              "cells bridge { box = { min = [0, 0, 0] max = [0, 0, 0] } block = \"minecraft:stone\" }\n";
          case "extension" -> "transport bridge { length = 4 }\n";
          default -> throw new IllegalArgumentException(fields[2]);
        };
    Files.writeString(
        root.resolve("track.ae"), "transport rail { target = " + target + " }\n" + bridge);
    var checkpoint = WorkerListFixtures.checkpoint(root);
    var capture = WorkerSolve.capture(checkpoint).orElseThrow();
    var element =
        capture.binding().facts().elements().stream()
            .filter(value -> value.name().equals("rail"))
            .findFirst()
            .orElseThrow();
    assertTrue(WorkerBinding.element(capture.binding(), element).isPresent());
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
                        new JsonString("inspect"),
                        "element",
                        new JsonString("rail"),
                        "snapshot",
                        new JsonString(snapshot),
                        "serve",
                        new JsonInteger(PROTOCOL_VERSION))))
            .digits();
    var output = new ByteArrayOutputStream();
    var input = new PipedInputStream(PIPE_BUFFER_SIZE);
    var front = new PipedOutputStream(input);
    front.write(JobsCapturedConformanceTest.ack(job));
    front.flush();
    var channel = new ChildChannel(input, output);
    try (front;
        var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(root, new WorkerTools(root, new WorkerLists(root)), executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"inspect\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      executor.submit(() -> {}).get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      assertEquals(
          List.of(job),
          JobRecords.registered(output.toByteArray()),
          JobRecords.message(output.toByteArray(), TOOL_BEGIN_MESSAGE_ID).toString());
      jobs.handle(
          channel,
          json("{\"id\":2,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      var response = JobRecords.response(output.toByteArray(), JOB_START_RESPONSE_ID);
      String expected =
          fields[3].equals("element") ? "element:bridge:4" : "Unknown element: bridge";
      assertEquals(new JsonString("stopped"), response.members().get("outcome"));
      assertEquals(
          new JsonString(expected),
          ((JsonObject) response.members().get("report")).members().get("summary"));
    }
  }

  private static String lock(Map<String, String> mapping) {
    var values = new TreeMap<String, JsonValue>();
    mapping.forEach((key, value) -> values.put(key, new JsonString(value)));
    return new String(
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components", new JsonObject(values), "libraries", new JsonObject(Map.of())))),
        StandardCharsets.UTF_8);
  }

  private static byte[] generationData(String generation) throws Exception {
    String line =
        Files.readAllLines(FIXTURES.resolve("base/" + generation + ".generation")).stream()
            .filter(value -> value.startsWith("named_data="))
            .findFirst()
            .orElseThrow();
    return HexFormat.of().parseHex(line.substring("named_data=\"".length(), line.length() - 1));
  }

  private static JsonObject json(String text) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
            .value();
  }
}
