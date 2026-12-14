package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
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
  private static final int WAIT_TIMEOUT_SECONDS = 30;
  private static final int TOOL_BEGIN_MESSAGE_ID = 1;
  private static final int JOB_START_MESSAGE_ID = 1;
  private static final int JOB_RESULT_MESSAGE_ID = 2;

  /// The test either replaces paths before the callback or fails a compile while it is paused.
  private enum Replacement {
    PATHS("paths"),
    FAILED_COMPILE("failed_compile");

    private final String fixtureValue;

    Replacement(String fixtureValue) {
      this.fixtureValue = fixtureValue;
    }
  }

  private static final Path FIXTURES = TransportJobSite.FIXTURES;
  private static final List<String> NAMED =
      List.of("named-absent", "named-cells", "named-unrelated", "named-extension");

  @TempDir Path site;

  @AfterEach
  void clearCallbackPath() {
    System.clearProperty("assembly.generationCallback");
  }

  @Test
  void toolRetainsCapturedFilesAndDigests() throws Exception {
    callback("tool-captured", Replacement.PATHS);
  }

  @Test
  void acceptedToolSurvivesLaterFailedCompile() throws Exception {
    callback("tool-failed-compile", Replacement.FAILED_COMPILE);
  }

  private void callback(String name, Replacement replacement) throws Exception {
    var scenario = callbackScenario(name, replacement);
    Path root = Files.createDirectory(site.resolve(name));
    var transport = TransportJobSite.install(root, WorkerListFixtures.Variant.GENERATION);
    transport.writeTrackSite(
        """
        transport rail { width = 1 raw = "own.bin" dependency = bridge }
        transport bridge { length = 4 raw = "named.bin" }
        """);
    scenario.captured().install(root);
    Path observed = root.resolve("callback-observed");
    System.setProperty("assembly.generationCallback", observed.toString());

    var output = new ByteArrayOutputStream();
    var tools = new WorkerTools(root, new WorkerLists(root));
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    if (replacement == Replacement.FAILED_COMPILE) {
      callbackDuringFailedCompile(transport, scenario.replacement(), tools, channel);
    } else {
      var retained = retainedRail(transport, WorkerListFixtures.checkpoint(root));
      scenario.replacement().install(root);
      tools.handle(channel, TransportJobSite.inspectTool(TOOL_BEGIN_MESSAGE_ID), retained);
    }

    var response = JobRecords.message(output.toByteArray(), TOOL_BEGIN_MESSAGE_ID);
    assertTrue(response.members().containsKey("result"), response::toString);
    assertEquals(expectedCallback(scenario.captured()), Files.readAllLines(observed), name);
  }

  /// Hex preserves the fixture's exact bytes until they are written or fingerprinted.
  private record CallbackFiles(String ownHex, String namedHex) {
    void install(Path root) throws IOException {
      Path data = Files.createDirectories(root.resolve("data"));
      Files.write(data.resolve("own.bin"), HexFormat.of().parseHex(ownHex));
      Files.write(data.resolve("named.bin"), HexFormat.of().parseHex(namedHex));
    }
  }

  /// Both generations occupy the same paths, so any callback disk read sees the replacement.
  private record CallbackScenario(CallbackFiles captured, CallbackFiles replacement) {}

  private static CallbackScenario callbackScenario(String name, Replacement replacement)
      throws IOException {
    String[] fields = fixtureFields(name);
    assertEquals(
        List.of("callback", "a", "b", replacement.fixtureValue),
        List.of(fields).subList(FIRST_FIXTURE_FIELD_INDEX, FIXTURE_HEADER_FIELD_COUNT),
        name);
    var captured = callbackFiles("a");
    assertEquals(captured.ownHex(), fields[4].split(",", KEEP_TRAILING_EMPTY_FIELDS)[0], name);
    return new CallbackScenario(captured, callbackFiles("b"));
  }

  private static CallbackFiles callbackFiles(String generation) throws IOException {
    String own =
        Files.readAllLines(FIXTURES.resolve("base/" + generation + ".callback")).getFirst();
    return new CallbackFiles(own, generationData(generation));
  }

  private static void callbackDuringFailedCompile(
      TransportJobSite transport,
      CallbackFiles replacement,
      WorkerTools tools,
      ChildChannel channel)
      throws Exception {
    Path root = transport.root();
    var producer = new FailedCompileFixture(root);
    try {
      var retained = retainedRail(transport, producer.initial());
      try (var executor = Executors.newSingleThreadExecutor();
          var hold = new GenerationHold(root)) {
        var callback =
            executor.submit(() -> {
              tools.handle(channel, TransportJobSite.inspectTool(TOOL_BEGIN_MESSAGE_ID), retained);
              return null;
            });
        try {
          hold.awaitCallback();
          replacement.install(root);
          producer.fail(root.resolve("broken.ae"));
        } finally {
          try {
            hold.release();
            callback.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
          } finally {
            executor.shutdownNow();
          }
        }
      }
    } finally {
      producer.finish();
    }
  }

  private static List<String> expectedCallback(CallbackFiles captured) {
    byte[] named = HexFormat.of().parseHex(captured.namedHex());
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
    return List.of(captured.ownHex(), ownDigest, namedDigest);
  }

  @TestFactory
  Stream<DynamicTest> namedTargets() {
    return NAMED.stream().map(name -> dynamicTest(name, () -> named(name)));
  }

  private void named(String name) throws Exception {
    var scenario = namedScenario(name);
    Path root = Files.createDirectory(site.resolve(name));
    var transport = TransportJobSite.install(root, WorkerListFixtures.Variant.GENERATION);
    transport.writeTrackSite(scenario.track());
    var retained = retainedRail(transport, WorkerListFixtures.checkpoint(root));
    try (var job = transport.worker(retained, "inspect", "rail")) {
      job.start(JOB_START_MESSAGE_ID);
      job.awaitIdle();
      assertEquals(
          List.of(job.id()), job.registered(), job.message(JOB_START_MESSAGE_ID).toString());
      job.request(JOB_RESULT_MESSAGE_ID, "result");
      var response = job.response(JOB_RESULT_MESSAGE_ID);
      assertEquals(new JsonString("stopped"), response.members().get("outcome"));
      assertEquals(
          new JsonString(scenario.summary()),
          ((JsonObject) response.members().get("report")).members().get("summary"),
          name);
    }
  }

  /// Pairs a name binding with the exact report the solver must produce.
  private record NamedScenario(String track, String summary) {}

  private static NamedScenario namedScenario(String name) throws IOException {
    String[] fields = fixtureFields(name);
    assertEquals("named", fields[0], name);
    String target =
        switch (fields[1]) {
          case "direct" -> "bridge";
          case "unrelated" -> "other";
          default -> throw new IllegalArgumentException(fields[1]);
        };
    String bridge =
        switch (fields[2]) {
          case "absent" -> "";
          case "cells" ->
              "cells bridge { box = { min = [0, 0, 0] max = [0, 0, 0] } block = \"minecraft:stone\" }\n";
          case "extension" -> "transport bridge { length = 4 }\n";
          default -> throw new IllegalArgumentException(fields[2]);
        };
    String summary =
        switch (fields[3]) {
          case "element" -> "element:bridge:4";
          case "illegal_argument", "Unknown element: bridge" -> "Unknown element: bridge";
          default -> throw new IllegalArgumentException(fields[3]);
        };
    return new NamedScenario("transport rail { target = " + target + " }\n" + bridge, summary);
  }

  private static Delivery.Retained retainedRail(TransportJobSite transport, JsonObject checkpoint)
      throws IOException {
    var capture = WorkerSolve.capture(checkpoint).orElseThrow();
    var element =
        capture.binding().facts().elements().stream()
            .filter(value -> value.name().equals("rail"))
            .findFirst()
            .orElseThrow();
    assertTrue(WorkerBinding.element(capture.binding(), element).isPresent());
    return transport.retained(checkpoint);
  }

  private static String[] fixtureFields(String name) throws IOException {
    return Files.readString(FIXTURES.resolve(name).resolve("case.txt"))
        .trim()
        .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
  }

  private static String generationData(String generation) throws IOException {
    String line =
        Files.readAllLines(FIXTURES.resolve("base/" + generation + ".generation")).stream()
            .filter(value -> value.startsWith("named_data="))
            .findFirst()
            .orElseThrow();
    return line.substring("named_data=\"".length(), line.length() - 1);
  }
}
