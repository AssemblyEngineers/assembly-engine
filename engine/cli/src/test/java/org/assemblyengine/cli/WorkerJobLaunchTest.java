package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises live job admission and its registration barrier using a captured compile.
class WorkerJobLaunchTest {
  private static final int TIMEOUT_SECONDS = 30;
  private static final long SERVE = 1;
  private static final long START_ID = 1;
  private static final long BEGIN_ID = 2;
  private static final int CONTENT_MODIFIED = -32801;
  private static final int BLOCKED_REQUEST = -32803;

  @TempDir Path site;

  /// Installs the solver and tool in the same captured site, without any world connection.
  @BeforeEach
  void installSite() throws IOException {
    var mapping = new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [9, 9, 9] }
          uses = ["fixture.transport", "fixture.earthworks"]
        }
        """);
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    Files.writeString(site.resolve("bank.ae"), "bank bank1 { width = 41 }\n");
  }

  @Test
  void refusesRequestsNamingThePreviousSnapshot() throws Exception {
    String previous = retained().snapshot().orElseThrow();
    Files.writeString(site.resolve("track.ae"), "transport changed {}\n");
    var current = retained();
    assertNotEquals(previous, current.snapshot().orElseThrow());
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    try (var authoring = Executors.newSingleThreadExecutor()) {
      tools.handle(channel, begin(previous), current);
      var jobs = new WorkerJobs(site, tools, authoring);
      jobs.handle(channel, start(previous), current);
      awaitIdle(authoring);
      assertTrue(tools.openSession().isEmpty());
    }
    var expected =
        new JsonObject(
            Map.of(
                "code",
                new JsonInteger(CONTENT_MODIFIED),
                "message",
                new JsonString("Content modified")));
    assertEquals(
        expected, JobRecords.message(output.toByteArray(), BEGIN_ID).members().get("error"));
    assertEquals(
        expected, JobRecords.message(output.toByteArray(), START_ID).members().get("error"));
    assertNoJob(output);
  }

  @Test
  void refusesStartWhenAnEarlierToolRequestOpensBeforePreparation() throws Exception {
    var retained = retained();
    String snapshot = retained.snapshot().orElseThrow();
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    var releaseOpen = new CompletableFuture<Void>();
    try (var authoring = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, tools, authoring);
      var opening =
          authoring.submit(() -> {
            releaseOpen.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            tools.handle(channel, begin(snapshot), retained);
            return null;
          });
      try {
        jobs.handle(channel, start(snapshot), retained);
      } finally {
        releaseOpen.complete(null);
      }
      opening.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      awaitIdle(authoring);
      var session =
          assertInstanceOf(
              JsonString.class,
              JobRecords.response(output.toByteArray(), BEGIN_ID).members().get("session"));
      assertEquals(new JsonString("1"), session);
      var expected =
          new JsonObject(
              Map.of(
                  "code", new JsonInteger(BLOCKED_REQUEST),
                  "message", new JsonString("Session open"),
                  "data", new JsonObject(Map.of("session", session))));
      assertEquals(
          expected, JobRecords.message(output.toByteArray(), START_ID).members().get("error"));
    }
    assertNoJob(output);
  }

  @Test
  void cancelledRegistrationLeavesThePreviousJobDirectoryUntouched() throws Exception {
    var retained = retained();
    String snapshot = retained.snapshot().orElseThrow();
    String expectedJob =
        Fingerprint.of(
                json(
                    """
                    {"component":"fixture.transport","element":"track","serve":%d,"snapshot":"%s","solver":"route"}
                    """
                        .formatted(SERVE, snapshot)))
            .digits();
    Path directory = Files.createDirectories(site.resolve(".ae/jobs").resolve(expectedJob));
    Path previous = Files.writeString(directory.resolve("result.json"), "previous");
    var output = new RegistrationOutput();
    var failure = new CompletableFuture<Throwable>();
    var tools = new WorkerTools(site, new WorkerLists(site));
    try (var input = new PipedInputStream();
        var authoring =
            Executors.newSingleThreadExecutor(task ->
                Thread.ofPlatform()
                    .uncaughtExceptionHandler((_, thrown) -> failure.complete(thrown))
                    .unstarted(task))) {
      var jobs = new WorkerJobs(site, tools, authoring);
      var front = new PipedOutputStream(input);
      byte[] registration;
      try {
        jobs.handle(new ChildChannel(input, output), start(snapshot), retained);
        assertEquals(expectedJob, output.job.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertEquals("previous", Files.readString(previous));
        registration = output.toByteArray();
      } finally {
        front.close();
      }
      var stopped =
          assertInstanceOf(
              UncheckedIOException.class, failure.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertEquals("child input ended", stopped.getCause().getMessage());
      assertArrayEquals(registration, output.toByteArray());
    }
    try (var files = Files.list(directory)) {
      assertEquals(List.of(previous), files.toList());
    }
    assertEquals("previous", Files.readString(previous));
  }

  /// Captures the actual compile checkpoint and uses its declarations in the worker delivery.
  private Delivery.Retained retained() throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site);
    var binding = ToolBinding.read(checkpoint);
    var load = binding.facts().load().orElseThrow();
    var current =
        new Delivery.Current(
            new JsonObject(
                Map.of(
                    "rootUri", new JsonString(site.toUri().toString()),
                    "capabilities", new JsonObject(Map.of()))),
            List.of());
    var kinds = binding.metadata().orElseThrow().kinds().stream().map(Delivery.Kind::of).toList();
    return new Delivery.Retained(
        Optional.of(binding.id()),
        false,
        Optional.of(
            new Delivery.Load(
                load.fingerprints(),
                load.uses(),
                kinds,
                Optional.of(checkpoint),
                0,
                current,
                SERVE)));
  }

  /// Refusal must precede both registration and any creation of the jobs directory.
  private void assertNoJob(ByteArrayOutputStream output) throws IOException {
    assertTrue(JobRecords.registered(output.toByteArray()).isEmpty());
    assertTrue(Files.notExists(site.resolve(".ae/jobs")));
  }

  private static void awaitIdle(ExecutorService authoring) throws Exception {
    authoring.submit(() -> {}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  /// Names the snapshot explicitly so a newer delivery cannot silently retarget the solve.
  private static JsonObject start(String snapshot) {
    return json(
        """
        {"id":%d,"method":"ae/job/start","params":{"component":"fixture.transport","solver":"route",
        "target":{"path":"track.ae","snapshot":"%s","start":{"line":0,"character":0}}}}
        """
            .formatted(START_ID, snapshot));
  }

  /// Opens an independent tool session using the same retained generation as the solve.
  private static JsonObject begin(String snapshot) {
    return json(
        """
        {"id":%d,"method":"ae/tool/begin","params":{"component":"fixture.earthworks","tool":"zeta",
        "target":{"path":"bank.ae","snapshot":"%s","start":{"line":0,"character":0}}}}
        """
            .formatted(BEGIN_ID, snapshot));
  }

  private static JsonObject json(String text) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
            .value();
  }

  /// Unblocks the test only after a complete registration transfer reaches the front.
  private static final class RegistrationOutput extends ByteArrayOutputStream {
    private final CompletableFuture<String> job = new CompletableFuture<>();

    @Override
    public void flush() throws IOException {
      try {
        JobRecords.registered(toByteArray()).stream().findFirst().ifPresent(job::complete);
      } catch (EOFException _) {
        // The channel flushes each fragment before the whole control is readable.
      }
    }
  }
}
