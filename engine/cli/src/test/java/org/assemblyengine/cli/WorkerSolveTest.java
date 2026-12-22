package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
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
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Preparation uses a transferred checkpoint and its retained component generation.
class WorkerSolveTest {
  private static final int WORKER_TIMEOUT_SECONDS = WorkerSolveChannel.TIMEOUT_SECONDS;
  private static final int BOUNDARY_POLL_MILLIS = 10;
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int WORLD_ORIGIN = 0;
  private static final int GROUND_LEVEL = 1;
  private static final int OUTSIDE_CAPTURED_SNAPSHOT = 50;
  private static final List<Position> NO_REMOVAL_REQUEST = null;
  private static final int SERVE_NUMBER = 1;
  private static final int DOCUMENT_VERSION = 5;
  private static final int MAGIC_PREFIX_LENGTH = 8;
  private static final int COMPONENT_DIGEST_PREFIX_LENGTH = 7;
  private static final String ROUTE_SOURCE = "transport track {}\n";
  private static final String ROUTE_SNAPSHOT = "snapshot";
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
    route("track.ae");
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
    writeLock(solveComponents());
    writeRouteSite(9, "\"fixture.transport\", \"fixture.earthworks\"");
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

  @Test
  void aRunningStartSharesOnlyWithItsSnapshotAndServeSession() throws Exception {
    var route = route("track.ae");
    var original = checkpoint();
    var retained = route.retained(ROUTE_SNAPSHOT, original);
    writeRouteSite(8, "\"fixture.transport\"");
    var changed = checkpoint();
    String changedSnapshot = TransportJobSite.snapshot(changed);
    long anotherServe = SERVE_NUMBER + 1L;
    try (var worker = new WorkerSolveChannel(site);
        var hold = new SolverHold(site)) {
      var jobs = worker.newJobs();
      jobs.handle(worker.channel(), route.start(1), retained);
      worker.acknowledge(1, route.job());
      hold.awaitEntry();

      jobs.handle(worker.channel(), route.start(2), route.retained(changedSnapshot, changed));
      jobs.handle(
          worker.channel(), route.start(3), route.retained(ROUTE_SNAPSHOT, original, anotherServe));
      jobs.handle(worker.channel(), route.start(4, "route", changedSnapshot), retained);
      jobs.handle(
          worker.channel(), route.start(5), route.retained(ROUTE_SNAPSHOT, null, SERVE_NUMBER));
      jobs.handle(worker.channel(), route.start(6, "route", ROUTE_SNAPSHOT, 1), retained);
      for (int id : List.of(2, 3, 4, 5, 6)) {
        assertFalse(worker.transcript().contains("\"id\":" + id + ","), worker::transcript);
      }
      hold.release();

      String changedJob = RouteSite.job(changedSnapshot, SERVE_NUMBER);
      String otherSessionJob = RouteSite.job(ROUTE_SNAPSHOT, anotherServe);
      worker.acknowledge(2, changedJob);
      worker.acknowledge(3, otherSessionJob);
      worker.awaitIdle();
      assertEquals(new JsonString(changedJob), worker.response(2).members().get("job"));
      assertEquals(new JsonString(otherSessionJob), worker.response(3).members().get("job"));
      for (int id : List.of(4, 5)) {
        assertEquals(new JsonInteger(-32801), errorObject(worker, id).members().get("code"));
        assertEquals("Content modified", error(worker, id));
      }
      assertEquals("Unknown element", error(worker, 6));
      assertEquals(
          List.of(route.job(), changedJob, otherSessionJob),
          JobRecords.registered(worker.output()));
    }
  }

  /// The cancellation operation exercised by the worker test.
  private enum JobAction {
    CANCEL("cancel"),
    DISCARD("discard");

    private final String method;

    JobAction(String method) {
      this.method = method;
    }
  }

  /// The point at which the cancellation reaches the worker.
  private enum Boundary {
    BEFORE_SOLVER_EXIT,
    AFTER_SOLVER_EXIT
  }

  private void cancellationBeforeFinish(JobAction action, Boundary boundary) throws Exception {
    var route = route("track.ae");
    var retained = route.retained(ROUTE_SNAPSHOT, checkpoint());
    System.setProperty("assembly.solveFixtureLate", "yes");
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    try (var worker = new WorkerSolveChannel(site);
        var hold = new SolverHold(site)) {
      var jobs = worker.newJobs();
      jobs.restore(route.records(json("{\"outcome\":\"old\"}")));
      queueCompetingStarts(route, retained, worker, jobs);
      worker.acknowledge(4, route.job());
      hold.awaitEntry();

      jobs.handle(worker.channel(), route.start(5, "route", ROUTE_SNAPSHOT), retained);
      assertEquals("Unknown solver", error(worker, 1));
      for (int id : List.of(4, 10, 5)) {
        assertEquals(new JsonString(route.job()), worker.response(id).members().get("job"));
      }
      queueWaitingResultAndRefusals(route, retained, worker, jobs);
      synchronized (jobs) {
        // Holding the finish monitor lets a late request win even after the solver returned.
        if (boundary == Boundary.AFTER_SOLVER_EXIT) {
          hold.release();
          awaitFinish(worker.authoringThread());
        }
        jobs.handle(worker.channel(), route.request(2, action.method), retained);
        jobs.handle(worker.channel(), route.request(3, action.method), retained);
        hold.release();
      }
      if (action == JobAction.DISCARD) worker.acknowledgeDiscard(route.job());
      worker.awaitIdle();
      assertCancelled(route, worker, action, boundary);
    } finally {
      System.clearProperty("assembly.solveFixtureLate");
      System.clearProperty("assembly.solveFixtureResult");
    }
  }

  private static void queueCompetingStarts(
      RouteSite route, Delivery.Retained retained, WorkerSolveChannel worker, WorkerJobs jobs)
      throws IOException {
    var release = new CountDownLatch(1);
    worker.enqueue(() -> {
      try {
        release.await();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      }
    });
    try {
      jobs.handle(worker.channel(), route.start(1, "missing", null), retained);
      jobs.handle(worker.channel(), route.start(4, "route", ROUTE_SNAPSHOT), retained);
      jobs.handle(worker.channel(), route.start(10), retained);
    } finally {
      release.countDown();
    }
  }

  private static void queueWaitingResultAndRefusals(
      RouteSite route, Delivery.Retained retained, WorkerSolveChannel worker, WorkerJobs jobs)
      throws IOException {
    jobs.restore(route.records(json("{\"outcome\":\"stale\"}")));
    jobs.handle(worker.channel(), route.request(6, "result"), retained);
    jobs.handle(worker.channel(), route.start(7, "route", "other"), retained);
    jobs.handle(
        worker.channel(),
        route.start(8),
        new Delivery.Retained(retained.snapshot(), false, Optional.empty()));
    jobs.handle(
        worker.channel(),
        route.start(9),
        new Delivery.Retained(retained.snapshot(), true, retained.load()));
    assertFalse(worker.transcript().contains("\"id\":6,"), worker::transcript);
  }

  /// There is no callback between the solver returning and publication taking the jobs monitor.
  private static void awaitFinish(Thread thread) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
    while (System.nanoTime() < deadline) {
      if (thread.getState() == Thread.State.BLOCKED
          && Arrays.stream(thread.getStackTrace())
              .anyMatch(frame ->
                  frame.getClassName().equals(WorkerJobs.class.getName())
                      && frame.getMethodName().equals("finish"))) {
        return;
      }
      Thread.sleep(BOUNDARY_POLL_MILLIS);
    }
    throw new AssertionError(
        "authoring thread did not reach finish: " + Arrays.toString(thread.getStackTrace()));
  }

  private static void assertCancelled(
      RouteSite route, WorkerSolveChannel worker, JobAction action, Boundary boundary)
      throws IOException {
    for (int id : List.of(2, 3)) {
      assertEquals(JsonNull.NULL, worker.message(id).members().get("result"), worker::transcript);
    }
    assertEquals(new JsonString("cancelled"), worker.response(6).members().get("outcome"));
    assertEquals("Content modified", error(worker, 7));
    assertEquals("Content modified", error(worker, 8));
    assertEquals(new JsonInteger(-32801), errorObject(worker, 8).members().get("code"));
    assertEquals("Compile stopped", error(worker, 9));

    String sent = worker.transcript();
    if (boundary == Boundary.BEFORE_SOLVER_EXIT) {
      assertFalse(sent.contains("ae/job/progress"), sent);
    }
    for (String forbidden :
        List.of(
            "\"outcome\":\"done\"",
            "/solution",
            "\"edit\":{",
            "\"outcome\":\"stale\"",
            "\"outcome\":\"old\"")) {
      assertFalse(sent.contains(forbidden), sent);
    }
    assertEquals(
        action == JobAction.DISCARD ? 1 : 0,
        sent.split("job_discarded", KEEP_TRAILING_EMPTY_FIELDS).length - 1,
        sent);
    assertEquals(List.of(route.job()), JobRecords.registered(worker.output()));
    assertTrue(Files.notExists(route.directory()), route.directory()::toString);
  }

  @Test
  void registeredSolverEndsAndReturnsItsRetainedResult() throws Exception {
    var route = route("track.ae");
    var retained = route.retained(ROUTE_SNAPSHOT, checkpoint());
    assertStoppedResultAndDiscard(route, retained);
    assertJobDirectoryFailure(route, retained);
  }

  private void assertStoppedResultAndDiscard(RouteSite route, Delivery.Retained retained)
      throws Exception {
    try (var worker = new WorkerSolveChannel(site)) {
      var jobs = worker.newJobs();
      jobs.handle(worker.channel(), route.start(1), retained);
      worker.acknowledge(1, route.job());
      worker.awaitIdle();

      jobs.restore(route.records(json("{\"outcome\":\"stale\"}")));
      jobs.handle(worker.channel(), route.request(2, "result"), retained);
      var stopped =
          new JsonObject(
              Map.of(
                  "job", new JsonString(route.job()),
                  "outcome", new JsonString("stopped"),
                  "files", new JsonArray(List.of()),
                  "edit", JsonNull.NULL,
                  "report", json("{\"summary\":\"track:9\",\"stops\":[]}")));
      assertEquals(stopped, worker.response(2), worker::transcript);

      var replacement = worker.newJobs();
      replacement.restore(route.records(stopped));
      replacement.handle(worker.channel(), route.request(3, "result"), retained);
      assertEquals(stopped, worker.response(3), worker::transcript);
      worker.discard(replacement, route.request(4, "discard"), retained, route.job());
      assertEquals(JsonNull.NULL, worker.message(4).members().get("result"));
      replacement.restore(route.records(stopped));
      replacement.handle(worker.channel(), route.request(5, "result"), retained);
      assertEquals("Unknown job", error(worker, 5));
      assertTrue(Files.notExists(route.directory()), route.directory()::toString);
    }
  }

  private void assertJobDirectoryFailure(RouteSite route, Delivery.Retained retained)
      throws Exception {
    Path jobsRoot = route.directory().getParent();
    Files.delete(jobsRoot);
    Files.writeString(jobsRoot, "not a directory");
    try (var worker = new WorkerSolveChannel(site)) {
      var waiting = worker.takeLater();
      worker.awaitTake();
      var jobs = worker.newJobs();
      jobs.handle(worker.channel(), route.start(6), retained);
      worker.acknowledge(6, route.job());

      var failed = assertThrows(ExecutionException.class, worker::awaitIdle);
      var authoringFailure = assertInstanceOf(UncheckedIOException.class, failed.getCause());
      var directoryFailure =
          assertInstanceOf(FileSystemException.class, authoringFailure.getCause());
      assertEquals(
          route.directory().toString(), directoryFailure.getFile(), directoryFailure::toString);
      var closed =
          assertThrows(
              ExecutionException.class,
              () -> waiting.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertEquals(
          "child channel closed",
          assertInstanceOf(IOException.class, closed.getCause()).getMessage());
      assertEquals("not a directory", Files.readString(jobsRoot));
    }
  }

  private static String error(WorkerSolveChannel worker, long id) throws IOException {
    return ((JsonString) errorObject(worker, id).members().get("message")).value();
  }

  private static JsonObject errorObject(WorkerSolveChannel worker, long id) throws IOException {
    return assertInstanceOf(
        JsonObject.class, worker.message(id).members().get("error"), worker::transcript);
  }

  @Test
  void successfulSolveWritesPinnedEnvelopeAndProjectsEachTakenResult() throws Exception {
    var route = route("design/track.ae");
    var captured = checkpoint();
    var retained = route.retained(ROUTE_SNAPSHOT, captured);
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    try (var worker = new WorkerSolveChannel(site)) {
      var jobs = worker.newJobs();
      JsonObject newer;
      try (var hold = new SolverHold(site)) {
        jobs.handle(worker.channel(), route.start(20), retained);
        worker.acknowledge(20, route.job());
        hold.awaitEntry();
        newer = queueResultsAndChangeDesign(route, retained, worker, jobs);
      }
      worker.awaitIdle();

      var result = worker.response(WAITING_RESULT_REQUEST_ID);
      byte[] envelope = assertPinnedEnvelope(route, captured);
      var offer = assertTakenResult(route, worker, result, envelope);
      assertCompletedResult(route, retained, worker, jobs, newer, result, envelope);
      var rebound = assertRestoredResult(route, worker, offer);
      assertDeclaredOutputs(route, retained, worker, jobs, rebound, captured);
    } finally {
      System.clearProperty("assembly.solveFixtureResult");
      System.clearProperty("assembly.solveFixtureMember");
    }
  }

  private JsonObject queueResultsAndChangeDesign(
      RouteSite route, Delivery.Retained retained, WorkerSolveChannel worker, WorkerJobs jobs)
      throws Exception {
    var buffer =
        new JsonObject(
            Map.of(
                "path", new JsonString(route.path),
                "text", new JsonString(ROUTE_SOURCE),
                "version", new JsonInteger(DOCUMENT_VERSION)));
    var waiter =
        route.retained(
            ROUTE_SNAPSHOT,
            retained.load().orElseThrow().checkpoint().orElseThrow(),
            route.editor(List.of(buffer), List.of()));
    jobs.handle(worker.channel(), route.request(WAITING_RESULT_REQUEST_ID, "result"), waiter);
    jobs.handle(worker.channel(), route.request(LATE_RESULT_REQUEST_ID, "result"), retained);

    Files.writeString(site.resolve(route.path), "transport changed {}\n");
    writeRouteSite(8, "\"fixture.transport\"");
    return checkpoint();
  }

  private static byte[] assertPinnedEnvelope(RouteSite route, JsonObject captured)
      throws IOException {
    byte[] envelope = Files.readAllBytes(route.solution());
    assertEquals(
        "AEJOBDAT", new String(envelope, 0, MAGIC_PREFIX_LENGTH, StandardCharsets.US_ASCII));
    assertEquals(1, envelope[MAGIC_PREFIX_LENGTH]);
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
            "answer",
            new JsonObject(Map.of()),
            EditorResult.ProtectionsRead.NOT_ASKED);
    assertArrayEquals(Engine.solvedEnvelope(context, new byte[] {1, 2, 3}), envelope);
    var payload = Engine.solvedPayload(envelope, "answer");
    assertEquals(3, payload.remaining());
    assertEquals(1, payload.get());
    return envelope;
  }

  private JsonObject assertTakenResult(
      RouteSite route, WorkerSolveChannel worker, JsonObject result, byte[] envelope)
      throws IOException {
    assertEquals(new JsonString("done"), result.members().get("outcome"));
    assertFalse(result.members().containsKey("acceptance"), result::toString);
    assertFalse(result.members().containsKey("refused"), result::toString);
    var late = worker.response(LATE_RESULT_REQUEST_ID);
    assertInstanceOf(JsonObject.class, late.members().get("edit"), late::toString);
    assertFalse(late.members().containsKey("refused"), late::toString);

    var changes = documentChanges(result);
    assertEquals(1, changes.size());
    var offer = assertInstanceOf(JsonObject.class, changes.getFirst());
    assertEquals(new JsonString("solvedFile"), offer.members().get("kind"));
    assertEquals(
        new JsonString(site.resolve("data/solved/track.answer").toUri().toString()),
        offer.members().get("newUri"));
    assertEquals(
        new JsonString(Fingerprint.of(envelope).text()),
        offer.members().get("solutionFingerprint"));
    assertEquals(
        new JsonString(Fingerprint.of(ROUTE_SOURCE.getBytes(StandardCharsets.UTF_8)).text()),
        offer.members().get("designFingerprint"));
    assertEquals(JsonNull.NULL, offer.members().get("previousFingerprint"));
    assertEquals(route.solutionFiles(), result.members().get("files"));
    assertEquals(new JsonInteger(DOCUMENT_VERSION), offer.members().get("version"));
    assertEquals(new JsonString("solved:9"), report(result).members().get("summary"));
    return offer;
  }

  private static void assertCompletedResult(
      RouteSite route,
      Delivery.Retained retained,
      WorkerSolveChannel worker,
      WorkerJobs jobs,
      JsonObject newer,
      JsonObject result,
      byte[] envelope)
      throws IOException {
    jobs.handle(
        worker.channel(),
        route.request(REBOUND_RESULT_REQUEST_ID, "result"),
        route.retained("newer", newer));
    assertRefused(worker, REBOUND_RESULT_REQUEST_ID, "unknown_element");

    jobs.handle(worker.channel(), route.request(40, "cancel"), retained);
    jobs.handle(worker.channel(), route.request(COMPLETED_RESULT_REQUEST_ID, "result"), retained);
    var completed = worker.response(COMPLETED_RESULT_REQUEST_ID);
    assertEquals(new JsonString("done"), completed.members().get("outcome"));
    assertEquals(result.members().get("files"), completed.members().get("files"));
    assertArrayEquals(envelope, Files.readAllBytes(route.solution()));
  }

  private Delivery.Retained assertRestoredResult(
      RouteSite route, WorkerSolveChannel worker, JsonObject offer) throws Exception {
    var replacement = worker.newJobs();
    replacement.restore(JobRecords.read(worker.output()));
    Files.writeString(site.resolve(route.path), ROUTE_SOURCE);
    var rebound = checkpoint();
    var retained = route.retained("rebound", rebound);
    replacement.handle(
        worker.channel(), route.request(RESTORED_RESULT_REQUEST_ID, "result"), retained);
    var result = worker.response(RESTORED_RESULT_REQUEST_ID);
    var restored = new LinkedHashMap<>(offer.members());
    restored.put("version", JsonNull.NULL);
    assertEquals(List.of(new JsonObject(restored)), documentChanges(result));
    assertFalse(result.members().containsKey("refused"), result::toString);

    var syntax = route.retained("syntax", rebound, route.editor(List.of(), List.of(route.path)));
    replacement.handle(worker.channel(), route.request(SYNTAX_RESULT_REQUEST_ID, "result"), syntax);
    assertRefused(worker, SYNTAX_RESULT_REQUEST_ID, "syntax");

    Files.writeString(site.resolve(route.path), ROUTE_SOURCE + "\n");
    replacement.handle(
        worker.channel(), route.request(CONTENT_MODIFIED_RESULT_REQUEST_ID, "result"), retained);
    assertRefused(worker, CONTENT_MODIFIED_RESULT_REQUEST_ID, "content_modified");

    var locked = route.retained("locked", lockedDesign(rebound));
    replacement.handle(
        worker.channel(), route.request(LOCKED_LIBRARY_RESULT_REQUEST_ID, "result"), locked);
    assertRefused(worker, LOCKED_LIBRARY_RESULT_REQUEST_ID, "locked_library");
    Files.writeString(site.resolve(route.path), ROUTE_SOURCE);
    return retained;
  }

  private static JsonObject lockedDesign(JsonObject checkpoint) {
    var locked = new LinkedHashMap<>(checkpoint.members());
    var metadata = new LinkedHashMap<>(((JsonObject) locked.get("metadata")).members());
    metadata.put("libraries", new JsonObject(Map.of("design", new JsonArray(List.of()))));
    locked.put("metadata", new JsonObject(metadata));
    return new JsonObject(locked);
  }

  private void assertDeclaredOutputs(
      RouteSite route,
      Delivery.Retained retained,
      WorkerSolveChannel worker,
      WorkerJobs jobs,
      Delivery.Retained rebound,
      JsonObject captured)
      throws Exception {
    System.setProperty("assembly.solveFixtureResult", "ready");
    jobs.handle(worker.channel(), route.start(27), retained);
    worker.acknowledge(27, route.job());
    worker.awaitIdle();
    assertEquals(List.of(route.job(), route.job()), JobRecords.registered(worker.output()));
    jobs.handle(worker.channel(), route.request(SOLVED_RESULT_REQUEST_ID, "result"), rebound);
    var solved = solutionCase("solution-solved");
    assertEquals("solved", solved.member());
    var declaration =
        ToolBinding.read(captured).metadata().orElseThrow().kinds().stream()
            .filter(kind ->
                kind.component().equals("fixture.transport") && kind.name().equals("transport"))
            .findFirst()
            .orElseThrow();
    assertTrue(declaration.solved().orElseThrow().contains("answer"));
    assertEquals("DATA_FILE", declaration.members().get("answer"));

    var solvedResult = worker.response(SOLVED_RESULT_REQUEST_ID);
    assertEquals(new JsonString(solved.outcome()), solvedResult.members().get("outcome"));
    assertInstanceOf(JsonObject.class, solvedResult.members().get("edit"), solvedResult::toString);
    assertFalse(solvedResult.members().containsKey("refused"), solvedResult::toString);
    assertTrue(Files.exists(route.solution()), route.solution()::toString);

    var raw = solutionCase("solution-raw");
    assertEquals("DATA_FILE", declaration.members().get(raw.member()));
    assertFalse(declaration.solved().orElseThrow().contains(raw.member()));
    System.setProperty("assembly.solveFixtureMember", raw.member());
    jobs.handle(worker.channel(), route.start(31), retained);
    worker.acknowledge(31, route.job());
    worker.awaitIdle();
    assertEquals(
        List.of(route.job(), route.job(), route.job()), JobRecords.registered(worker.output()));
    jobs.handle(worker.channel(), route.request(RAW_RESULT_REQUEST_ID, "result"), rebound);
    var rawResult = worker.response(RAW_RESULT_REQUEST_ID);
    assertEquals(new JsonString(raw.outcome()), rawResult.members().get("outcome"));
    assertEquals(JsonNull.NULL, rawResult.members().get("edit"));
    assertFalse(rawResult.members().containsKey("refused"), rawResult::toString);
    var summary = (JsonString) report(rawResult).members().get("summary");
    assertTrue(summary.value().contains("raw is not a data file member of track"), summary::value);
    assertEquals(new JsonArray(List.of()), rawResult.members().get("files"));
  }

  /// The output member and expected outcome of a conformance case.
  private record SolutionCase(String member, String outcome) {}

  private static SolutionCase solutionCase(String name) throws IOException {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs", name, "case.txt");
    String[] fields = Files.readString(fixture).trim().split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(3, fields.length, fixture::toString);
    assertEquals("solution", fields[0], fixture::toString);
    return new SolutionCase(fields[1], fields[2]);
  }

  private static List<JsonValue> documentChanges(JsonObject result) {
    var edit = assertInstanceOf(JsonObject.class, result.members().get("edit"), result::toString);
    return assertInstanceOf(JsonArray.class, edit.members().get("documentChanges"), edit::toString)
        .elements();
  }

  private static JsonObject report(JsonObject result) {
    return assertInstanceOf(JsonObject.class, result.members().get("report"), result::toString);
  }

  private static void assertRefused(WorkerSolveChannel worker, long request, String reason)
      throws IOException {
    assertEquals(
        new JsonObject(Map.of("reason", new JsonString(reason))),
        worker.response(request).members().get("refused"),
        worker::transcript);
  }

  /// Reads a test request as a JSON object.
  private static JsonObject json(String value) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(value.getBytes(StandardCharsets.UTF_8)))
            .value();
  }

  @Test
  void selectedWorldAndPhysicsRemainPinnedAfterFilesChange() throws Exception {
    var mapping = solveComponents();
    String pack = WorkerListFixtures.installPhysics(site);
    Path packPath =
        site.resolve(".ae/components/" + pack.substring(COMPONENT_DIGEST_PREFIX_LENGTH) + ".jar");
    mapping.put("fixture.physics", pack);
    writeLock(mapping);
    writeRouteSite(9, "\"fixture.transport\", \"fixture.physics\"");
    Files.writeString(site.resolve("track.ae"), ROUTE_SOURCE);

    var stored = installSelectedWorld();
    var captured = checkpoint(stored.selection());
    var missingRegistry =
        checkpoint(new EditorInputs(stored.selection().snapshot(), Optional.empty()));
    assertTrue(WorkerSolve.prepare(missingRegistry, "track", new Name("route")).isEmpty());
    mapping.remove("fixture.physics");
    writeLock(mapping);
    writeRouteSite(9, "\"fixture.transport\"");
    assertWorldWithoutPhysics(stored.selection());

    Files.writeString(stored.snapshot(), "changed");
    Files.writeString(stored.registry(), "changed");
    Files.write(packPath, new byte[] {0});
    var problem = WorkerSolve.prepare(captured, "track", new Name("route")).orElseThrow().problem();
    assertCapturedObservations(problem);
    assertCapturedPhysics(problem);
  }

  /// The on-disk inputs and the selection used to capture their original bytes.
  private record StoredWorld(Path snapshot, Path registry, EditorInputs selection) {}

  private StoredWorld installSelectedWorld() throws IOException {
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
    return new StoredWorld(snapshotPath, registryPath, selected);
  }

  private void assertWorldWithoutPhysics(EditorInputs selected) throws Exception {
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
  }

  private static void assertCapturedObservations(WorkerProblem problem) {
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
  }

  private static void assertCapturedPhysics(WorkerProblem problem) {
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

  private RouteSite route(String designPath) throws IOException {
    var fingerprints = solveComponents();
    writeLock(fingerprints);
    writeRouteSite(9, "\"fixture.transport\"");
    Path design = site.resolve(designPath);
    Files.createDirectories(design.getParent());
    Files.writeString(design, ROUTE_SOURCE);
    return new RouteSite(designPath, fingerprints);
  }

  private Map<String, String> solveComponents() throws IOException {
    var components =
        new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE));
    components.remove("fixture.roads");
    return components;
  }

  private void writeLock(Map<String, String> fingerprints) throws IOException {
    var components = new TreeMap<String, JsonValue>();
    fingerprints.forEach((name, digest) -> components.put(name, new JsonString(digest)));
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

  private void writeRouteSite(int limit, String uses) throws IOException {
    Files.writeString(
        site.resolve("site.ae"),
        String.format(
            Locale.ROOT,
            """
            site town {
              language = 1
              dimension = "minecraft:overworld"
              bounds = { min = [0, 0, 0] max = [%d, %d, %d] }
              uses = [%s]
            }
            """,
            limit,
            limit,
            limit,
            uses));
  }

  /// One route job is pinned to its original snapshot even when later requests carry newer loads.
  private final class RouteSite {
    private final String path;
    private final Map<String, String> fingerprints;
    private final JsonObject initialization =
        new JsonObject(
            Map.of(
                "rootUri", new JsonString(site.toUri().toString()),
                "capabilities", new JsonObject(Map.of())));
    private final String job = job(ROUTE_SNAPSHOT, SERVE_NUMBER);

    private RouteSite(String path, Map<String, String> fingerprints) {
      this.path = path;
      this.fingerprints = Map.copyOf(fingerprints);
    }

    private Delivery.Current editor(List<JsonObject> buffers, List<String> syntax) {
      return new Delivery.Current(initialization, buffers, syntax);
    }

    private Delivery.Retained retained(String snapshot, JsonObject checkpoint) {
      return retained(snapshot, checkpoint, SERVE_NUMBER);
    }

    private Delivery.Retained retained(
        String snapshot, @Nullable JsonObject checkpoint, long serve) {
      return retained(snapshot, checkpoint, editor(List.of(), List.of()), serve);
    }

    private Delivery.Retained retained(
        String snapshot, JsonObject checkpoint, Delivery.Current current) {
      return retained(snapshot, checkpoint, current, SERVE_NUMBER);
    }

    private Delivery.Retained retained(
        String snapshot, @Nullable JsonObject checkpoint, Delivery.Current current, long serve) {
      var load =
          new Delivery.Load(
              fingerprints,
              List.of("fixture.transport"),
              List.of(),
              Optional.ofNullable(checkpoint),
              0,
              current,
              serve);
      return new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
    }

    private String job() {
      return job;
    }

    private static String job(String snapshot, long serve) {
      return Fingerprint.of(
              new JsonObject(
                  Map.of(
                      "component", new JsonString("fixture.transport"),
                      "solver", new JsonString("route"),
                      "element", new JsonString("track"),
                      "snapshot", new JsonString(snapshot),
                      "serve", new JsonInteger(serve))))
          .digits();
    }

    private Path directory() {
      return site.resolve(".ae/jobs").resolve(job);
    }

    private Path solution() {
      return directory().resolve("solution");
    }

    private JsonArray solutionFiles() {
      return new JsonArray(List.of(new JsonString(".ae/jobs/" + job + "/solution")));
    }

    private JsonObject records(JsonObject record) {
      return new JsonObject(Map.of(job, record));
    }

    private JsonObject start(long id) {
      return start(id, "route", null);
    }

    private JsonObject start(long id, String solver, String snapshot) {
      return start(id, solver, snapshot, 0);
    }

    private JsonObject start(long id, String solver, String snapshot, int line) {
      var target = new LinkedHashMap<String, JsonValue>();
      target.put("path", new JsonString(path));
      target.put(
          "start",
          new JsonObject(Map.of("line", new JsonInteger(line), "character", new JsonInteger(0))));
      if (snapshot != null) target.put("snapshot", new JsonString(snapshot));
      return jobRequest(
          id,
          "start",
          Map.of(
              "component", new JsonString("fixture.transport"),
              "solver", new JsonString(solver),
              "target", new JsonObject(target)));
    }

    private JsonObject request(long id, String action) {
      return jobRequest(id, action, Map.of("job", new JsonString(job)));
    }

    private static JsonObject jobRequest(long id, String action, Map<String, JsonValue> params) {
      return new JsonObject(
          Map.of(
              "id", new JsonInteger(id),
              "method", new JsonString("ae/job/" + action),
              "params", new JsonObject(params)));
    }
  }

  /// A file handshake works across the isolated solver loader and always releases the solver on
  /// exit.
  private static final class SolverHold implements AutoCloseable {
    private static final String PROPERTY = "assembly.solveFixtureHold";
    private final Path hold;
    private final Path entered;

    private SolverHold(Path site) throws IOException {
      hold = Files.createFile(site.resolve("solve-hold"));
      entered = site.resolve("solve-waiting");
      System.setProperty(PROPERTY, hold.toString());
    }

    private void awaitEntry() throws IOException, InterruptedException {
      try (var watcher = hold.getFileSystem().newWatchService()) {
        hold.getParent().register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_TIMEOUT_SECONDS);
        while (Files.notExists(entered)) {
          var key = watcher.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
          if (key == null) {
            assertTrue(
                Files.exists(entered), () -> "solver did not publish readiness at " + entered);
            return;
          }
          key.pollEvents();
          if (!key.reset())
            throw new IOException("solver hold directory vanished: " + hold.getParent());
        }
      }
    }

    private void release() throws IOException {
      Files.deleteIfExists(hold);
    }

    @Override
    public void close() throws IOException {
      try {
        release();
      } finally {
        System.clearProperty(PROPERTY);
      }
    }
  }

  private JsonObject checkpoint() throws Exception {
    return checkpoint(EditorInputs.NONE);
  }

  private JsonObject checkpoint(EditorInputs editorInputs) throws Exception {
    return WorkerListFixtures.checkpoint(site, editorInputs);
  }
}
