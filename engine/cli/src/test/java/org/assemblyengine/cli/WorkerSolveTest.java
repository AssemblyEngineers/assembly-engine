package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.authoring.api.ElementArea;
import org.assemblyengine.authoring.api.ElementAreaPath;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.lsp.CompileChannel;
import org.assemblyengine.lsp.LspServer;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Preparation uses a transferred checkpoint and its retained component generation.
class WorkerSolveTest {
  private static final int PIPE_BUFFER_SIZE = 8192;
  private static final int LATCH_COUNT = 1;
  private static final int WORKER_TIMEOUT_SECONDS = 30;
  private static final int BOUNDARY_POLL_MILLIS = 10;
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int WORLD_ORIGIN = 0;
  private static final int GROUND_LEVEL = 1;
  private static final int OUTSIDE_CAPTURED_SNAPSHOT = 50;
  private static final List<Position> NO_REMOVAL_REQUEST = null;
  private static final int INITIAL_LOAD_ID = 0;
  private static final int INITIAL_LOAD_VERSION = 1;
  private static final int PROTOCOL_VERSION = 1;
  private static final int FIRST_FRAME_ID = 0;
  private static final int DOCUMENT_VERSION = 5;
  private static final int MAGIC_PREFIX_START = 0;
  private static final int MAGIC_PREFIX_LENGTH = 8;
  private static final int EXPECTED_FIRST_BYTE = 1;
  private static final int EXPECTED_REMAINING_BYTES = 3;
  private static final int FIRST_PAYLOAD_BYTE = 1;
  private static final int EXPECTED_FIRST_REGISTRATION_COUNT = 3;
  private static final int EXPECTED_SECOND_REGISTRATION_COUNT = 4;
  private static final int COMPONENT_DIGEST_PREFIX_LENGTH = 7;
  private static final int SOLUTION_FIXTURE_FIELD_START = 0;
  private static final int SOLUTION_FIXTURE_FIELD_COUNT = 2;
  private static final long BLOCKED_REQUEST_ID = 2;
  private static final long WAITING_RESULT_REQUEST_ID = 21;
  private static final long REBOUND_RESULT_REQUEST_ID = 22;
  private static final long RESTORED_RESULT_REQUEST_ID = 23;
  private static final long SYNTAX_RESULT_REQUEST_ID = 24;
  private static final long CONTENT_MODIFIED_RESULT_REQUEST_ID = 25;
  private static final long LOCKED_LIBRARY_RESULT_REQUEST_ID = 26;
  private static final long SOLVED_RESULT_REQUEST_ID = 28;
  private static final long LATE_RESULT_REQUEST_ID = 29;
  private static final long RAW_RESULT_REQUEST_ID = 32;
  private static final long COMPLETED_RESULT_REQUEST_ID = 41;

  @TempDir Path site;

  @Test
  void standaloneSelectionChecksSolverBeforeTarget() throws Exception {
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
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    var captured = checkpoint();

    assertEquals(
        new WorkerSolve.Selection.Refused(Cause.UNKNOWN_SOLVER),
        WorkerSolve.select(captured, "fixture.transport", new Name("missing"), "missing"));
    assertEquals(
        new WorkerSolve.Selection.Refused(Cause.UNKNOWN_ELEMENT),
        WorkerSolve.select(captured, "fixture.transport", new Name("route"), "missing"));
    assertInstanceOf(
        WorkerSolve.Selection.Ready.class,
        WorkerSolve.select(captured, "fixture.transport", new Name("route"), "track"));
  }

  @Test
  void standaloneSelectionRefusesWrongKindAfterSolverLookup() throws Exception {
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
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\", \"fixture.earthworks\"] }");
    Files.writeString(site.resolve("bank.ae"), "bank embankment { width = 1 }\n");
    var captured = checkpoint();

    assertEquals(
        new WorkerSolve.Selection.Refused(Cause.UNKNOWN_SOLVER),
        WorkerSolve.select(captured, "fixture.transport", new Name("missing"), "embankment"));
    assertEquals(
        new WorkerSolve.Selection.Refused(Cause.WRONG_KIND),
        WorkerSolve.select(captured, "fixture.transport", new Name("route"), "embankment"));
  }

  @Test
  void concurrentDiscardsShareOneRemovalAfterTheSolverExits() throws Exception {
    cancellationBeforeFinish(JobAction.DISCARD, Boundary.BEFORE_SOLVER_EXIT);
  }

  @Test
  void lateCancelSuppressesReturnedSolution() throws Exception {
    cancellationBeforeFinish(JobAction.CANCEL, Boundary.AFTER_SOLVER_EXIT);
  }

  @Test
  void lateDiscardSuppressesReturnedSolution() throws Exception {
    cancellationBeforeFinish(JobAction.DISCARD, Boundary.AFTER_SOLVER_EXIT);
  }

  /// The cancellation operation exercised by the worker test.
  private enum JobAction {
    CANCEL,
    DISCARD
  }

  /// The point at which the cancellation reaches the worker.
  private enum Boundary {
    BEFORE_SOLVER_EXIT,
    AFTER_SOLVER_EXIT
  }

  private void cancellationBeforeFinish(JobAction action, Boundary boundary) throws Exception {
    String method =
        switch (action) {
          case CANCEL -> "cancel";
          case DISCARD -> "discard";
        };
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
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    var captured = checkpoint();
    var current =
        new Delivery.Current(
            new JsonObject(
                Map.of(
                    "rootUri",
                    new JsonString(site.toUri().toString()),
                    "capabilities",
                    new JsonObject(Map.of()))),
            List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(captured),
            INITIAL_LOAD_ID,
            current,
            INITIAL_LOAD_VERSION);
    var retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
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
                        new JsonString("snapshot"),
                        "serve",
                        new JsonInteger(PROTOCOL_VERSION))))
            .digits();
    Path hold = Files.writeString(site.resolve("solve-hold"), "hold");
    System.setProperty("assembly.solveFixtureHold", hold.toString());
    System.setProperty("assembly.solveFixtureLate", "yes");
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    var input = new PipedInputStream(PIPE_BUFFER_SIZE);
    var front = new PipedOutputStream(input);
    ack(front, job);
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(input, output);
    var authoringThread = new AtomicReference<Thread>();
    try (var executor =
        Executors.newSingleThreadExecutor(task -> {
          Thread thread = new Thread(task);
          authoringThread.set(thread);
          return thread;
        })) {
      var jobs = new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
      jobs.restore(
          new JsonObject(Map.of(job, new JsonObject(Map.of("outcome", new JsonString("old"))))));
      var release = new CountDownLatch(LATCH_COUNT);
      var barrier =
          executor.submit(() -> {
            release.await();
            return null;
          });
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"missing\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      jobs.handle(
          channel,
          json(
              "{\"id\":4,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"snapshot\":\"snapshot\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      jobs.handle(
          channel,
          json(
              "{\"id\":10,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      release.countDown();
      barrier.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
      while (Files.notExists(site.resolve("solve-waiting")) && System.nanoTime() < deadline)
        Thread.sleep(BOUNDARY_POLL_MILLIS);
      if (Files.notExists(site.resolve("solve-waiting"))) Files.deleteIfExists(hold);
      assertTrue(Files.exists(site.resolve("solve-waiting")));
      jobs.handle(
          channel,
          json(
              "{\"id\":5,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"snapshot\":\"snapshot\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      String running = output.toString(StandardCharsets.UTF_8);
      assertTrue(running.contains("\"message\":\"Unknown solver\"},\"id\":1"), running);
      assertTrue(running.contains("\"id\":4,\"jsonrpc\":\"2.0\",\"result\":"), running);
      assertTrue(running.contains("\"id\":10,\"jsonrpc\":\"2.0\",\"result\":"), running);
      assertTrue(running.contains("\"id\":5,\"jsonrpc\":\"2.0\",\"result\":"), running);
      jobs.restore(
          new JsonObject(Map.of(job, new JsonObject(Map.of("outcome", new JsonString("stale"))))));
      jobs.handle(
          channel,
          json("{\"id\":6,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      jobs.handle(
          channel,
          json(
              "{\"id\":7,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"snapshot\":\"other\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      String start =
          "\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}";
      jobs.handle(
          channel,
          json("{\"id\":8," + start + "}"),
          new Delivery.Retained(Optional.of("snapshot"), false, Optional.empty()));
      jobs.handle(
          channel,
          json("{\"id\":9," + start + "}"),
          new Delivery.Retained(Optional.of("snapshot"), true, Optional.of(load)));
      assertTrue(!output.toString(StandardCharsets.UTF_8).contains("\"id\":6,"));
      synchronized (jobs) {
        if (boundary == Boundary.AFTER_SOLVER_EXIT) {
          Files.delete(hold);
          long finishDeadline =
              System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
          boolean finishing = false;
          while (System.nanoTime() < finishDeadline) {
            Thread thread = authoringThread.get();
            finishing =
                thread != null
                    && thread.getState() == Thread.State.BLOCKED
                    && Arrays.stream(thread.getStackTrace())
                        .anyMatch(frame ->
                            frame.getClassName().equals(WorkerJobs.class.getName())
                                && frame.getMethodName().equals("finish"));
            if (finishing) break;
            Thread.sleep(BOUNDARY_POLL_MILLIS);
          }
          assertTrue(finishing, "authoring thread reached finish after returning a solution");
        }
        jobs.handle(
            channel,
            json(
                "{\"id\":2,\"method\":\"ae/job/"
                    + method
                    + "\",\"params\":{\"job\":\""
                    + job
                    + "\"}}"),
            retained);
        jobs.handle(
            channel,
            json(
                "{\"id\":3,\"method\":\"ae/job/"
                    + method
                    + "\",\"params\":{\"job\":\""
                    + job
                    + "\"}}"),
            retained);
        Files.deleteIfExists(hold);
      }
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      String sent = output.toString(StandardCharsets.UTF_8);
      assertTrue(sent.contains("\"id\":2,\"jsonrpc\":\"2.0\",\"result\":null"), sent);
      assertTrue(sent.contains("\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null"), sent);
      assertTrue(sent.contains("\"outcome\":\"cancelled\""), sent);
      if (boundary == Boundary.BEFORE_SOLVER_EXIT)
        assertTrue(!sent.contains("ae/job/progress"), sent);
      assertTrue(!sent.contains("\"outcome\":\"done\""), sent);
      assertTrue(!sent.contains("/solution"), sent);
      assertTrue(!sent.contains("\"edit\":{"), sent);
      assertTrue(!sent.contains("\"outcome\":\"stale\""), sent);
      assertTrue(!sent.contains("\"outcome\":\"old\""), sent);
      assertTrue(sent.contains("\"message\":\"Content modified\""), sent);
      assertTrue(sent.contains("\"code\":-32801,\"message\":\"Content modified\"},\"id\":8"), sent);
      assertTrue(sent.contains("\"message\":\"Compile stopped\""), sent);
      assertTrue(sent.contains("\"message\":\"Compile stopped\"},\"id\":9"), sent);
      int expectedDiscardedEvents = method.equals("discard") ? LATCH_COUNT : 0;
      assertEquals(
          expectedDiscardedEvents,
          sent.split("job_discarded", KEEP_TRAILING_EMPTY_FIELDS).length - 1);
      assertTrue(Files.notExists(site.resolve(".ae/jobs/" + job)));
    } finally {
      Files.deleteIfExists(hold);
      System.clearProperty("assembly.solveFixtureHold");
      System.clearProperty("assembly.solveFixtureLate");
      System.clearProperty("assembly.solveFixtureResult");
      front.close();
      input.close();
    }
  }

  @Test
  void registeredSolverEndsAndReturnsItsRetainedResult() throws Exception {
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
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    var captured = checkpoint();
    var current =
        new Delivery.Current(
            new JsonObject(
                Map.of(
                    "rootUri",
                    new JsonString(site.toUri().toString()),
                    "capabilities",
                    new JsonObject(Map.of()))),
            List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(captured),
            INITIAL_LOAD_ID,
            current,
            INITIAL_LOAD_VERSION);
    var retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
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
                        new JsonString("snapshot"),
                        "serve",
                        new JsonInteger(PROTOCOL_VERSION))))
            .digits();
    var input = new PipedInputStream(PIPE_BUFFER_SIZE);
    var front = new PipedOutputStream(input);
    ack(front, job);
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(input, output);
    var lists = new WorkerLists(site);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, new WorkerTools(site, lists), executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      jobs.restore(
          new JsonObject(Map.of(job, new JsonObject(Map.of("outcome", new JsonString("stale"))))));
      jobs.handle(
          channel,
          json("{\"id\":2,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      String sent = output.toString(StandardCharsets.UTF_8);
      assertTrue(sent.contains("\"outcome\":\"stopped\""), sent);
      assertTrue(sent.contains("\"summary\":\"track:9\""), sent);
      assertEquals(JsonNull.NULL, response(output, BLOCKED_REQUEST_ID).members().get("edit"));
      assertTrue(!response(output, BLOCKED_REQUEST_ID).members().containsKey("refused"));
      var record =
          new JsonObject(
              Map.of(
                  "job",
                  new JsonString(job),
                  "outcome",
                  new JsonString("stopped"),
                  "files",
                  new JsonArray(List.of()),
                  "edit",
                  JsonNull.NULL,
                  "report",
                  new JsonObject(
                      Map.of(
                          "summary",
                          new JsonString("track:9"),
                          "stops",
                          new JsonArray(List.of())))));
      var replacement = new WorkerJobs(site, new WorkerTools(site, lists), executor);
      replacement.restore(new JsonObject(Map.of(job, record)));
      replacement.handle(
          channel,
          json("{\"id\":3,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      replacement.handle(
          channel,
          json("{\"id\":4,\"method\":\"ae/job/discard\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      replacement.restore(new JsonObject(Map.of(job, record)));
      replacement.handle(
          channel,
          json("{\"id\":5,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      String after = output.toString(StandardCharsets.UTF_8);
      assertTrue(after.contains("\"id\":3,\"jsonrpc\":\"2.0\",\"result\":"), after);
      assertTrue(after.contains("\"id\":5,\"jsonrpc\":\"2.0\""), after);
      assertTrue(after.contains("\"message\":\"Unknown job\""), after);
      assertTrue(Files.notExists(site.resolve(".ae/jobs/" + job)));
    } finally {
      front.close();
      input.close();
    }
    Files.delete(site.resolve(".ae/jobs"));
    Files.writeString(site.resolve(".ae/jobs"), "not a directory");
    var failingInput = new PipedInputStream(PIPE_BUFFER_SIZE);
    var failingFront = new PipedOutputStream(failingInput);
    ack(failingFront, job);
    var failingChannel = new ChildChannel(failingInput, new ByteArrayOutputStream());
    try (var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, new WorkerTools(site, lists), executor);
      var waiting =
          CompletableFuture.supplyAsync(() -> {
            try {
              return failingChannel.take();
            } catch (IOException failure) {
              throw new UncheckedIOException(failure);
            }
          });
      jobs.handle(
          failingChannel,
          json(
              "{\"id\":6,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      assertThrows(
          ExecutionException.class, () -> waiting.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    } finally {
      failingFront.close();
      failingInput.close();
    }
  }

  @Test
  void successfulSolveWritesPinnedEnvelopeAndProjectsEachTakenResult() throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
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
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    String source = "transport track {}\n";
    Files.createDirectory(site.resolve("design"));
    Files.writeString(site.resolve("design/track.ae"), source);
    var captured = checkpoint();
    var initialization =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(site.toUri().toString()),
                "capabilities",
                new JsonObject(Map.of())));
    var current = new Delivery.Current(initialization, List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(captured),
            INITIAL_LOAD_ID,
            current,
            INITIAL_LOAD_VERSION);
    var retained = new Delivery.Retained(Optional.of("snapshot"), false, Optional.of(load));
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
                        new JsonString("snapshot"),
                        "serve",
                        new JsonInteger(PROTOCOL_VERSION))))
            .digits();
    Path hold = Files.writeString(site.resolve("solve-hold"), "hold");
    System.setProperty("assembly.solveFixtureHold", hold.toString());
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    var input = new PipedInputStream(PIPE_BUFFER_SIZE);
    var front = new PipedOutputStream(input);
    ack(front, job);
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(input, output);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var jobs = new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
      jobs.handle(
          channel,
          json(
              "{\"id\":20,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"design/track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
      while (Files.notExists(site.resolve("solve-waiting")) && System.nanoTime() < deadline)
        Thread.sleep(BOUNDARY_POLL_MILLIS);
      assertTrue(Files.exists(site.resolve("solve-waiting")));
      var buffer =
          new JsonObject(
              Map.of(
                  "path",
                  new JsonString("design/track.ae"),
                  "text",
                  new JsonString(source),
                  "version",
                  new JsonInteger(DOCUMENT_VERSION)));
      var waiterLoad =
          new Delivery.Load(
              mapping,
              load.uses(),
              java.util.List.of(),
              Optional.of(captured),
              INITIAL_LOAD_ID,
              new Delivery.Current(initialization, List.of(buffer)),
              INITIAL_LOAD_VERSION);
      var waiter = new Delivery.Retained(retained.snapshot(), false, Optional.of(waiterLoad));
      jobs.handle(
          channel,
          json("{\"id\":21,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          waiter);
      jobs.handle(
          channel,
          json("{\"id\":29,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      Files.writeString(site.resolve("design/track.ae"), "transport changed {}\n");
      Files.writeString(
          site.resolve("site.ae"),
          "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [8, 8, 8] } uses = [\"fixture.transport\"] }");
      var newer = checkpoint();
      Files.delete(hold);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);

      var response = response(output, WAITING_RESULT_REQUEST_ID);
      assertEquals(new JsonString("done"), response.members().get("outcome"));
      assertTrue(!response.members().containsKey("acceptance"));
      assertTrue(!response.members().containsKey("refused"));
      assertTrue(
          response(output, LATE_RESULT_REQUEST_ID).members().get("edit") instanceof JsonObject);
      assertTrue(!response(output, LATE_RESULT_REQUEST_ID).members().containsKey("refused"));
      var changes =
          ((JsonArray)
                  ((JsonObject) response.members().get("edit")).members().get("documentChanges"))
              .elements();
      assertEquals(1, changes.size());
      var offer = (JsonObject) changes.getFirst();
      assertEquals(new JsonString("solvedFile"), offer.members().get("kind"));
      byte[] envelope = Files.readAllBytes(site.resolve(".ae/jobs/" + job + "/solution"));
      assertEquals(
          "AEJOBDAT",
          new String(envelope, MAGIC_PREFIX_START, MAGIC_PREFIX_LENGTH, StandardCharsets.US_ASCII));
      assertEquals(EXPECTED_FIRST_BYTE, envelope[MAGIC_PREFIX_LENGTH]);
      var pinned = ToolBinding.read(captured);
      var facts = pinned.facts();
      byte[] context =
          Engine.solvedContext(
              new EditorResult.SolvedBinding(
                  pinned.metadata().orElseThrow(),
                  facts.load().orElseThrow().uses(),
                  facts.authoring().orElseThrow().constraints().orElseThrow(),
                  facts.elements(),
                  facts.settings()),
              "track",
              "answer");
      assertArrayEquals(Engine.solvedEnvelope(context, new byte[] {1, 2, 3}), envelope);
      var payload = Engine.solvedPayload(envelope, "answer");
      assertEquals(EXPECTED_REMAINING_BYTES, payload.remaining());
      assertEquals(FIRST_PAYLOAD_BYTE, payload.get());
      assertEquals(
          new JsonString(site.resolve("data/solved/track.answer").toUri().toString()),
          offer.members().get("newUri"));
      assertEquals(
          new JsonString(Fingerprint.of(envelope).text()),
          offer.members().get("solutionFingerprint"));
      assertEquals(
          new JsonString(Fingerprint.of(source.getBytes(StandardCharsets.UTF_8)).text()),
          offer.members().get("designFingerprint"));
      assertEquals(JsonNull.NULL, offer.members().get("previousFingerprint"));
      assertEquals(
          new JsonArray(List.of(new JsonString(".ae/jobs/" + job + "/solution"))),
          response.members().get("files"));
      assertEquals(new JsonInteger(DOCUMENT_VERSION), offer.members().get("version"));
      assertEquals(
          new JsonString("solved:9"),
          ((JsonObject) response.members().get("report")).members().get("summary"));
      var latest =
          new Delivery.Retained(
              Optional.of("newer"),
              false,
              Optional.of(
                  new Delivery.Load(
                      mapping,
                      load.uses(),
                      java.util.List.of(),
                      Optional.of(newer),
                      INITIAL_LOAD_ID,
                      current,
                      INITIAL_LOAD_VERSION)));
      jobs.handle(
          channel,
          json("{\"id\":22,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          latest);
      assertEquals(
          json("{\"reason\":\"unknown_element\"}"),
          response(output, REBOUND_RESULT_REQUEST_ID).members().get("refused"));

      jobs.handle(
          channel,
          json("{\"id\":40,\"method\":\"ae/job/cancel\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      jobs.handle(
          channel,
          json("{\"id\":41,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          retained);
      assertEquals(
          new JsonString("done"),
          response(output, COMPLETED_RESULT_REQUEST_ID).members().get("outcome"));
      assertEquals(
          response.members().get("files"),
          response(output, COMPLETED_RESULT_REQUEST_ID).members().get("files"));
      assertArrayEquals(
          envelope, Files.readAllBytes(site.resolve(".ae/jobs/" + job + "/solution")));

      var records = JobRecords.read(output.toByteArray());
      var replacement =
          new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
      replacement.restore(json(new String(CanonicalJson.write(records), StandardCharsets.UTF_8)));
      Files.writeString(site.resolve("design/track.ae"), source);
      var rebound = checkpoint();
      var reboundLoad =
          new Delivery.Load(
              mapping,
              load.uses(),
              java.util.List.of(),
              Optional.of(rebound),
              INITIAL_LOAD_ID,
              current,
              INITIAL_LOAD_VERSION);
      var reboundRetained =
          new Delivery.Retained(Optional.of("rebound"), false, Optional.of(reboundLoad));
      replacement.handle(
          channel,
          json("{\"id\":23,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          reboundRetained);
      var restoredChanges =
          ((JsonArray)
                  ((JsonObject) response(output, RESTORED_RESULT_REQUEST_ID).members().get("edit"))
                      .members()
                      .get("documentChanges"))
              .elements();
      var restored = new java.util.LinkedHashMap<>(offer.members());
      restored.put("version", JsonNull.NULL);
      assertEquals(List.of(new JsonObject(restored)), restoredChanges);
      assertTrue(!response(output, RESTORED_RESULT_REQUEST_ID).members().containsKey("refused"));
      var syntaxLoad =
          new Delivery.Load(
              mapping,
              load.uses(),
              java.util.List.of(),
              Optional.of(rebound),
              INITIAL_LOAD_ID,
              new Delivery.Current(initialization, List.of(), List.of("design/track.ae")),
              INITIAL_LOAD_VERSION);
      replacement.handle(
          channel,
          json("{\"id\":24,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          new Delivery.Retained(Optional.of("syntax"), false, Optional.of(syntaxLoad)));
      assertEquals(
          json("{\"reason\":\"syntax\"}"),
          response(output, SYNTAX_RESULT_REQUEST_ID).members().get("refused"));
      Files.writeString(site.resolve("design/track.ae"), source + "\n");
      replacement.handle(
          channel,
          json("{\"id\":25,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          reboundRetained);
      assertEquals(
          json("{\"reason\":\"content_modified\"}"),
          response(output, CONTENT_MODIFIED_RESULT_REQUEST_ID).members().get("refused"));
      var lockedCheckpoint = new LinkedHashMap<>(rebound.members());
      var metadata =
          new LinkedHashMap<>(((JsonObject) rebound.members().get("metadata")).members());
      metadata.put("libraries", new JsonObject(Map.of("design", new JsonArray(List.of()))));
      lockedCheckpoint.put("metadata", new JsonObject(metadata));
      var lockedLoad =
          new Delivery.Load(
              mapping,
              load.uses(),
              java.util.List.of(),
              Optional.of(new JsonObject(lockedCheckpoint)),
              INITIAL_LOAD_ID,
              current,
              INITIAL_LOAD_VERSION);
      replacement.handle(
          channel,
          json("{\"id\":26,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          new Delivery.Retained(Optional.of("locked"), false, Optional.of(lockedLoad)));
      assertEquals(
          json("{\"reason\":\"locked_library\"}"),
          response(output, LOCKED_LIBRARY_RESULT_REQUEST_ID).members().get("refused"));

      Files.writeString(site.resolve("design/track.ae"), source);
      System.clearProperty("assembly.solveFixtureHold");
      System.setProperty("assembly.solveFixtureResult", "ready");
      jobs.handle(
          channel,
          json(
              "{\"id\":27,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"design/track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
      while (output
                  .toString(StandardCharsets.UTF_8)
                  .split("job_register", KEEP_TRAILING_EMPTY_FIELDS)
                  .length
              < EXPECTED_FIRST_REGISTRATION_COUNT
          && System.nanoTime() < deadline) Thread.sleep(BOUNDARY_POLL_MILLIS);
      assertEquals(
          EXPECTED_FIRST_REGISTRATION_COUNT,
          output
              .toString(StandardCharsets.UTF_8)
              .split("job_register", KEEP_TRAILING_EMPTY_FIELDS)
              .length);
      ack(front, job);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      jobs.handle(
          channel,
          json("{\"id\":28,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          reboundRetained);
      String[] solvedFixture =
          Files.readString(
                  Path.of(
                      System.getProperty("assembly.fixtureRoot"),
                      "jobs",
                      "solution-solved",
                      "case.txt"))
              .trim()
              .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      assertEquals(
          List.of("solution", "solved"),
          List.of(solvedFixture)
              .subList(SOLUTION_FIXTURE_FIELD_START, SOLUTION_FIXTURE_FIELD_COUNT));
      var declaration =
          ToolBinding.read(captured).metadata().orElseThrow().kinds().stream()
              .filter(kind ->
                  kind.component().equals("fixture.transport") && kind.name().equals("transport"))
              .findFirst()
              .orElseThrow();
      assertTrue(declaration.solved().orElseThrow().contains("answer"));
      assertEquals("DATA_FILE", declaration.members().get("answer"));
      assertEquals(
          new JsonString(solvedFixture[2]),
          response(output, SOLVED_RESULT_REQUEST_ID).members().get("outcome"));
      assertTrue(
          response(output, SOLVED_RESULT_REQUEST_ID).members().get("edit") instanceof JsonObject);
      assertTrue(!response(output, SOLVED_RESULT_REQUEST_ID).members().containsKey("refused"));
      assertTrue(Files.exists(site.resolve(".ae/jobs/" + job + "/solution")));

      String[] rawFixture =
          Files.readString(
                  Path.of(
                      System.getProperty("assembly.fixtureRoot"),
                      "jobs",
                      "solution-raw",
                      "case.txt"))
              .trim()
              .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
      assertEquals("solution", rawFixture[0]);
      assertEquals("DATA_FILE", declaration.members().get(rawFixture[1]));
      assertTrue(!declaration.solved().orElseThrow().contains(rawFixture[1]));
      System.setProperty("assembly.solveFixtureMember", rawFixture[1]);
      jobs.handle(
          channel,
          json(
              "{\"id\":31,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"design/track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
      while (output
                  .toString(StandardCharsets.UTF_8)
                  .split("job_register", KEEP_TRAILING_EMPTY_FIELDS)
                  .length
              < EXPECTED_SECOND_REGISTRATION_COUNT
          && System.nanoTime() < deadline) Thread.sleep(BOUNDARY_POLL_MILLIS);
      assertEquals(
          EXPECTED_SECOND_REGISTRATION_COUNT,
          output
              .toString(StandardCharsets.UTF_8)
              .split("job_register", KEEP_TRAILING_EMPTY_FIELDS)
              .length);
      ack(front, job);
      executor.submit(() -> {}).get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      jobs.handle(
          channel,
          json("{\"id\":32,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}"),
          reboundRetained);
      assertEquals(
          new JsonString(rawFixture[2]),
          response(output, RAW_RESULT_REQUEST_ID).members().get("outcome"));
      assertEquals(JsonNull.NULL, response(output, RAW_RESULT_REQUEST_ID).members().get("edit"));
      assertTrue(!response(output, RAW_RESULT_REQUEST_ID).members().containsKey("refused"));
      assertTrue(
          ((JsonString)
                  ((JsonObject) response(output, RAW_RESULT_REQUEST_ID).members().get("report"))
                      .members()
                      .get("summary"))
              .value()
              .contains("raw is not a data file member of track"));
      assertEquals(
          new JsonArray(List.of()), response(output, RAW_RESULT_REQUEST_ID).members().get("files"));
    } finally {
      Files.deleteIfExists(hold);
      System.clearProperty("assembly.solveFixtureHold");
      System.clearProperty("assembly.solveFixtureResult");
      System.clearProperty("assembly.solveFixtureMember");
      front.close();
      input.close();
    }
  }

  /// Reads a normal response while skipping the worker's streamed control frames.
  private static JsonObject response(ByteArrayOutputStream output, long id) throws Exception {
    return JobRecords.response(output.toByteArray(), id);
  }

  /// Sends the front's streamed acknowledgement for one registration.
  private static void ack(PipedOutputStream output, String job) throws Exception {
    var events =
        List.of(
            new JsonObject(Map.of("event", new JsonString("object"))),
            new JsonObject(Map.of("event", new JsonString("key"))),
            new JsonObject(Map.of("event", new JsonString("text"), "data", new JsonString("job"))),
            new JsonObject(Map.of("event", new JsonString("end"))),
            new JsonObject(Map.of("event", new JsonString("string"))),
            new JsonObject(Map.of("event", new JsonString("text"), "data", new JsonString(job))),
            new JsonObject(Map.of("event", new JsonString("end"))),
            new JsonObject(Map.of("event", new JsonString("key"))),
            new JsonObject(Map.of("event", new JsonString("text"), "data", new JsonString("kind"))),
            new JsonObject(Map.of("event", new JsonString("end"))),
            new JsonObject(Map.of("event", new JsonString("string"))),
            new JsonObject(
                Map.of("event", new JsonString("text"), "data", new JsonString("job_ack"))),
            new JsonObject(Map.of("event", new JsonString("end"))),
            new JsonObject(Map.of("event", new JsonString("end"))));
    for (int index = 0; index < events.size(); index++) {
      var fields = new LinkedHashMap<>(events.get(index).members());
      fields.put("version", new JsonInteger(PROTOCOL_VERSION));
      fields.put("id", new JsonInteger(FIRST_FRAME_ID));
      fields.put("ordinal", new JsonInteger(index));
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
  }

  /// Writes a single streamed-control envelope.
  private static void frame(PipedOutputStream output, JsonObject value) throws Exception {
    byte[] body = CanonicalJson.write(value);
    output.write(
        ("Ae-Frame: control\r\nContent-Length: " + body.length + "\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII));
    output.write(body);
    output.flush();
  }

  /// Reads a test request as a JSON object.
  private static JsonObject json(String value) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(value.getBytes(StandardCharsets.UTF_8)))
            .value();
  }

  @Test
  void selectedWorldAndPhysicsRemainPinnedAfterFilesChange() throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    String pack = WorkerListFixtures.installPhysics(site);
    Path packPath =
        site.resolve(".ae/components/" + pack.substring(COMPONENT_DIGEST_PREFIX_LENGTH) + ".jar");
    mapping.put("fixture.physics", pack);
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\", \"fixture.physics\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    Path original =
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "tiled-snapshots",
            "pool",
            "snapshots",
            "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae.json");
    String snapshot =
        Files.readString(original)
            .replace(
                "{\"chunk\":[",
                "{\"biomes\":{\"palette\":[\"minecraft:plains\",\"custom:frozen\"],\"runs\":[0,16,1,48]},\"chunk\":[")
            .replace(
                "{\"block\":\"minecraft:sand\",\"properties\":{}},{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[0,256,1,3840]",
                "{\"block\":\"minecraft:stone\",\"properties\":{}},{\"block\":\"minecraft:chest\",\"payload\":\"AAAA\",\"properties\":{\"facing\":\"north\",\"waterlogged\":\"true\"}},{\"block\":\"minecraft:air\",\"properties\":{}},{\"block\":\"minecraft:sand\",\"properties\":{}}],\"runs\":[0,2,1,1,2,253,3,1,0,1,2,3838]");
    byte[] snapshotBytes = snapshot.getBytes(StandardCharsets.UTF_8);
    String snapshotDigest = Fingerprint.of(snapshotBytes).digits();
    assertInstanceOf(
        Reading.Accepted.class, StoreReader.readSnapshot(snapshotDigest + ".json", snapshotBytes));
    Path snapshotPath =
        Files.createDirectories(site.resolve(".ae/snapshots")).resolve(snapshotDigest + ".json");
    Files.write(snapshotPath, snapshotBytes);
    String registryDigest = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
    Path registryPath =
        Files.createDirectories(site.resolve(".ae/registry")).resolve(registryDigest + ".json");
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            registryDigest + ".json"),
        registryPath);
    var selected =
        new EditorInputs(
            Optional.of(new DigestPrefix(snapshotDigest)),
            Optional.of(new DigestPrefix(registryDigest)));
    var checkpoint = checkpoint(selected);
    var missingRegistry = checkpoint(new EditorInputs(selected.snapshot(), Optional.empty()));
    assertTrue(WorkerSolve.prepare(missingRegistry, "track", new Name("route")).isEmpty());
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    mapping.remove("fixture.physics");
    components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    var withoutPack =
        WorkerSolve.prepare(checkpoint(selected), "track", new Name("route"))
            .orElseThrow()
            .problem();
    assertEquals(
        List.of(),
        withoutPack.stranded(List.of(new Position(WORLD_ORIGIN, WORLD_ORIGIN, WORLD_ORIGIN))));
    var member = new Name("answer");
    var originalContext = json(new String(withoutPack.context(member), StandardCharsets.UTF_8));
    var biomeOnly = new LinkedHashMap<>(originalContext.members());
    biomeOnly.put("areas", JsonNull.NULL);
    biomeOnly.put(
        "world",
        json("""
        {"world":[["biome",[0,0,0],"minecraft:plains"]]}
        """)
            .members()
            .get("world"));

    assertEquals(
        "minecraft:plains", withoutPack.world().biome(WORLD_ORIGIN, WORLD_ORIGIN, WORLD_ORIGIN));
    assertArrayEquals(CanonicalJson.write(new JsonObject(biomeOnly)), withoutPack.context(member));

    Files.writeString(snapshotPath, "changed");
    Files.writeString(registryPath, "changed");
    Files.write(packPath, new byte[] {0});
    var problem =
        WorkerSolve.prepare(checkpoint, "track", new Name("route")).orElseThrow().problem();
    int chestX = 2;
    var world = problem.world();
    var chest = world.blockState(chestX, WORLD_ORIGIN, WORLD_ORIGIN);
    assertEquals("minecraft:chest", chest.block());
    assertEquals(Map.of("facing", "north", "waterlogged", "true"), chest.properties());
    assertThrows(
        UnsupportedOperationException.class, () -> chest.properties().put("facing", "south"));
    assertTrue(world.hasBlockEntity(chestX, WORLD_ORIGIN, WORLD_ORIGIN));
    assertEquals(chest, world.blockState(chestX, WORLD_ORIGIN, WORLD_ORIGIN));
    int higherBiome = 4;
    assertEquals("custom:frozen", world.biome(chestX, higherBiome, WORLD_ORIGIN));
    assertEquals("minecraft:plains", world.biome(chestX, WORLD_ORIGIN, WORLD_ORIGIN));
    assertEquals("custom:frozen", world.biome(chestX, higherBiome, WORLD_ORIGIN));

    assertEquals(
        "Unknown cell at 50,1,0",
        assertThrows(
                IllegalStateException.class,
                () -> world.hasBlockEntity(OUTSIDE_CAPTURED_SNAPSHOT, GROUND_LEVEL, WORLD_ORIGIN))
            .getMessage());
    assertEquals(
        "Unknown cell at 50,1,0",
        assertThrows(
                IllegalStateException.class,
                () -> world.blockState(OUTSIDE_CAPTURED_SNAPSHOT, GROUND_LEVEL, WORLD_ORIGIN))
            .getMessage());
    assertEquals(
        "Unknown cell at 50,1,0",
        assertThrows(
                IllegalStateException.class,
                () -> world.biome(OUTSIDE_CAPTURED_SNAPSHOT, GROUND_LEVEL, WORLD_ORIGIN))
            .getMessage());
    var context = json(new String(problem.context(new Name("answer")), StandardCharsets.UTF_8));
    assertEquals(
        json("""
        {"world":[["biome",[2,0,0],"minecraft:plains"],["entity",[2,0,0],true],["state",[2,0,0],["minecraft:chest",{"facing":"north","waterlogged":"true"}]],["biome",[2,4,0],"custom:frozen"],["biome",[50,1,0],null],["entity",[50,1,0],null],["state",[50,1,0],null]]}
        """)
            .members()
            .get("world"),
        context.members().get("world"));

    assertEquals(
        List.of(new Position(WORLD_ORIGIN, GROUND_LEVEL, WORLD_ORIGIN)),
        problem.stranded(List.of(new Position(WORLD_ORIGIN, WORLD_ORIGIN, WORLD_ORIGIN))));
    assertThrows(NullPointerException.class, () -> problem.stranded(NO_REMOVAL_REQUEST));
    assertThrows(
        NullPointerException.class, () -> problem.stranded(Arrays.asList((Position) null)));
    assertEquals(
        "Unknown cell at 50,1,0",
        assertThrows(
                IllegalStateException.class,
                () ->
                    problem.stranded(
                        List.of(
                            new Position(OUTSIDE_CAPTURED_SNAPSHOT, GROUND_LEVEL, WORLD_ORIGIN))))
            .getMessage());
  }

  @Test
  void peerAreasKeepCapturedBoxesWithoutOpeningUnrelatedNamedReads() throws Exception {
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.ACCEPTANCE));
    mapping.remove("fixture.roads");
    var components = new TreeMap<String, JsonValue>();
    mapping.forEach((key, value) -> components.put(key, new JsonString(value)));
    var lock =
        new JsonObject(
            Map.of(
                "components", new JsonObject(components), "libraries", new JsonObject(Map.of())));
    Files.write(site.resolve("ae.lock"), CanonicalJson.write(lock));
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(
        site.resolve("track.ae"),
        """
        transport track { area = { min = [0, 0, 0] max = [5, 5, 5] } }
        transport peer {
          area = { min = [1, 1, 1] max = [6, 6, 6] }
          replant_from = { min = [5, 5, 5] max = [8, 8, 8] }
          areas = [
            { sample = { min = [0, 0, 0] max = [3, 3, 3] } },
            { box = { min = [2, 2, 2] max = [7, 7, 7] } }
          ]
          width = 4
        }
        transport absent {}
        """);
    var captured = checkpoint();
    Files.writeString(site.resolve("track.ae"), "transport track {}");

    var problem = WorkerSolve.prepare(captured, "track", new Name("route")).orElseThrow().problem();
    var top =
        new ElementArea(
            new Name("peer"),
            new Name("transport"),
            new Name("area"),
            new Box(new Position(1, 1, 1), new Position(6, 6, 6)));
    var nested =
        new ElementArea(
            new Name("peer"),
            new Name("transport"),
            new Name("areas"),
            new Box(new Position(2, 2, 2), new Position(7, 7, 7)));
    assertEquals(
        List.of(new ElementAreaPath(top, "area"), new ElementAreaPath(nested, "areas[1].box")),
        problem.otherAreaPaths());
    var context = json(new String(problem.context(new Name("answer")), StandardCharsets.UTF_8));

    assertEquals(List.of(top, nested), problem.otherAreas());
    assertThrows(UnsupportedOperationException.class, () -> problem.otherAreaPaths().clear());
    assertThrows(UnsupportedOperationException.class, () -> problem.otherAreas().clear());
    assertEquals(
        "Unknown element: peer",
        assertThrows(IllegalArgumentException.class, () -> problem.named(new Name("peer")))
            .getMessage());

    assertEquals(
        json("""
        {"areas":[["transport"],[["peer","transport","area",[[1,1,1],[6,6,6]]],["peer","transport","areas[1].box",[[2,2,2],[7,7,7]]]]]}
        """)
            .members()
            .get("areas"),
        context.members().get("areas"));
    var legacyOnly =
        WorkerSolve.prepare(captured, "track", new Name("route")).orElseThrow().problem();
    assertEquals(List.of(top, nested), legacyOnly.otherAreas());
    assertEquals(
        context, json(new String(legacyOnly.context(new Name("answer")), StandardCharsets.UTF_8)));
  }

  @Test
  void worldRetainsBothMethodDescriptors() {
    assertTrue(
        Arrays.stream(Problem.class.getDeclaredMethods())
            .anyMatch(method ->
                method.getName().equals("world") && method.getReturnType() == WorldView.class));
  }

  @Test
  void libraryBearingCheckpointPinsTheProblemAndSolver() throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE));
    mapping.remove("fixture.roads");
    byte[] descriptor = "{\"uses\":[\"fixture.transport\"]}".getBytes(StandardCharsets.UTF_8);
    var library =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(
                            new JsonString("library.json"),
                            new JsonString(Fingerprint.of(descriptor).text()))))));
    Path directory = Files.createDirectories(site.resolve(".ae/libraries/" + library.digits()));
    Files.write(directory.resolve("library.json"), descriptor);
    String components =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{"
            + components
            + "},\"libraries\":{\"fixture.library\":\""
            + library
            + "\"}}");
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport track {}\n");
    {
      var checkpoint = checkpoint();
      Files.writeString(directory.resolve("library.json"), "changed");
      Files.writeString(site.resolve("track.ae"), "changed");
      for (String fingerprint : mapping.values()) {
        Files.write(
            site.resolve(
                ".ae/components/" + fingerprint.substring(COMPONENT_DIGEST_PREFIX_LENGTH) + ".jar"),
            new byte[] {0});
      }

      var prepared = WorkerSolve.prepare(checkpoint, "track", new Name("route")).orElseThrow();
      var end =
          new SolveJob(prepared.catalog(), (_, _) -> {})
              .run(prepared.solver(), prepared.problem(), new Name("track"), List.of());
      assertEquals("track:9", assertInstanceOf(JobEnd.Stopped.class, end).outcome().summary());
      assertThrows(
          NullPointerException.class, () -> prepared.problem().stranded(NO_REMOVAL_REQUEST));
      assertThrows(
          NullPointerException.class,
          () -> prepared.problem().stranded(Arrays.asList((Position) null)));
      assertEquals(
          "No stored snapshot",
          assertThrows(IllegalStateException.class, () -> prepared.problem().stranded(List.of()))
              .getMessage());
      var changed = alteredDescriptor(checkpoint);
      assertTrue(WorkerSolve.prepare(changed, "track", new Name("route")).isEmpty());
      assertTrue(WorkerSolve.prepare(checkpoint, "missing", new Name("route")).isEmpty());
    }
  }

  /// Changes only the retained descriptor, leaving the lock and manifest intact.
  private static JsonObject alteredDescriptor(JsonObject checkpoint) {
    var result = new LinkedHashMap<>(checkpoint.members());
    var load = new LinkedHashMap<>(((JsonObject) result.get("registeredLoad")).members());
    var libraries = new LinkedHashMap<>(((JsonObject) load.get("libraries")).members());
    String path = libraries.keySet().iterator().next();
    var library = new LinkedHashMap<>(((JsonObject) libraries.get(path)).members());
    library.put("descriptor", new JsonString("e30="));
    libraries.put(path, new JsonObject(library));
    load.put("libraries", new JsonObject(libraries));
    result.put("registeredLoad", new JsonObject(load));
    return new JsonObject(result);
  }

  /// Captures the checkpoint sent by the compile process to its front.
  private JsonObject checkpoint() throws Exception {
    return checkpoint(EditorInputs.NONE);
  }

  private JsonObject checkpoint(EditorInputs editorInputs) throws Exception {
    var channel = new CaptureChannel();
    channel.inputs.add(
        List.of(
            new CompileChannel.Begin(
                new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString()))),
                true,
                JsonNull.NULL)));
    var runner =
        CompletableFuture.supplyAsync(
                () -> {
                  try {
                    return LspServer.compile(channel, editorInputs);
                  } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                  }
                })
            .whenComplete((_, failure) -> {
              if (failure != null) channel.retained.completeExceptionally(failure);
            });
    try {
      return channel.retained.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (TimeoutException failure) {
      throw new IllegalStateException(channel.diagnostics.toString(), failure);
    } finally {
      channel.inputs.add(List.of());
      runner.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
  }

  /// Records a compile's retained checkpoint while supplying its initialization.
  private static final class CaptureChannel implements CompileChannel {
    private final LinkedBlockingQueue<List<Input>> inputs = new LinkedBlockingQueue<>();
    private final CompletableFuture<JsonObject> retained = new CompletableFuture<>();
    private final List<String> diagnostics = new CopyOnWriteArrayList<>();

    @Override
    public Optional<Input> take() throws IOException {
      try {
        return inputs.take().stream().findFirst();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException(interrupted);
      }
    }

    @Override
    public void prepareBound(int compile, String snapshot, JsonObject value) {
      retained.complete(value);
    }

    @Override
    public void send(JsonObject message) {}

    @Override
    public void compileStarted(Started started) {}

    @Override
    public void compileEnded(int run) {}

    @Override
    public void compiled(int compile) {}

    @Override
    public void published(String path, Diagnostics diagnostics) {
      this.diagnostics.add(path + ": " + diagnostics);
    }

    @Override
    public void bound(int compile, String snapshot, JsonObject value) {}

    @Override
    public void resourceFailed(int compile, String snapshot, Map<String, Integer> versions) {
      retained.completeExceptionally(new IllegalStateException("checkpoint encoding failed"));
    }

    @Override
    public void accepted(JsonObject buffer) {}

    @Override
    public void closed(String path) {}

    @Override
    public void context(JsonObject context) {}

    @Override
    public void unblocked() {}

    @Override
    public void resynchronization(Resynchronization state) {}

    @Override
    public void resynchronizationTaken(Resynchronization state) {}
  }
}
