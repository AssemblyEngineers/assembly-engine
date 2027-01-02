package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.move;
import static org.assemblyengine.serve.Front.notification;
import static org.assemblyengine.serve.Front.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// What the front keeps of a compile process and hands the one that takes its place, the compile
/// limit and the identity it blocks, the changes a stop hands on, and the messages for the worker
/// that wait for the changes before them while a compile is blocked or the documents wait for their
/// text.
class RouterRestartTest {
  private static final int FIRST_BUFFER_VERSION = 1;
  private static final int SECOND_BUFFER_VERSION = 2;
  private static final int JOB_IDENTIFIER_LENGTH = 64;
  private static final int JOB_CHANNEL_ID = 70;
  private static final int ONE_EXPECTED_MESSAGE = 1;
  private static final int CONTENT_MODIFIED_ERROR_CODE = -32801;

  @Test
  void shutdownWaitsForRetiredCompilesAfterReplacementsStart() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.delayExit();
    CompletableFuture<Void> finished;
    try {
      first.exit();
      assertEquals(compileStopped("exited", LIMIT.toSeconds(), "{}"), front.read());
      front.send(request("1", "textDocument/hover", "{}"));
      var second = front.compile();
      assertTrue(second != first);
      second.delayExit();
      try {
        second.exit();
        assertEquals(stopped("1", "Compile stopped", "exited"), front.read());
        assertEquals(compileStopped("exited", LIMIT.toSeconds(), "{}"), front.read());
        front.send(request("2", "textDocument/hover", "{}"));
        var current = front.compile();
        assertTrue(current != second);
        front.router.clientEnded();
        finished = front.router.finishAsync();
        assertTrue(current.destroyed());
      } finally {
        second.releaseExit();
      }
      second.awaitProcessExit();
      assertThrows(TimeoutException.class, () -> finished.get(200, TimeUnit.MILLISECONDS));
      assertSame(finished, front.router.finishAsync());
    } finally {
      first.releaseExit();
    }
    finished.get(5, TimeUnit.SECONDS);
  }

  @Test
  void workerMoveDoesNotRetryExitedCompile() throws Exception {
    var front = initialized();
    front.compile().exit();
    assertEquals(compileStopped("exited", LIMIT.toSeconds(), "{}"), front.read());
    assertMoveWaitsForRequestAndActivation(front);
  }

  @Test
  void workerMoveDoesNotRetryResourceFailure() throws Exception {
    var front = initialized();
    front.compile().channel().resourceFailed(1, "A", Map.of());
    assertEquals(compileStopped("resource", LIMIT.toSeconds(), "{}"), front.read());
    assertMoveWaitsForRequestAndActivation(front);
  }

  private static void assertMoveWaitsForRequestAndActivation(Front front) throws Exception {
    assertEquals(1, front.children.of(Launcher.Role.COMPILE).size());
    String move = move("1", "h", 0);
    front.send(move);
    assertEquals(1, front.children.of(Launcher.Role.COMPILE).size());
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());

    String request = request("1", "ae/tool/list", "");
    front.send(request);
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    var replacement = front.compile();
    assertEquals("begin initialized", front.take(replacement));
    replacement.awaitOutputHandled();
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    assertEquals("activate", front.take(replacement));
    replacement.awaitOutputHandled();
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    var _ = front.ask(replacement);
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals(1, front.children.of(Launcher.Role.WORKER).size());
    var worker = front.children.of(Launcher.Role.WORKER).getFirst();
    assertEquals("retained none", front.take(worker));
    assertEquals(move, front.take(worker));
    assertEquals(request, front.take(worker));
  }

  @Test
  void replayFencePrecedesLaterInputsAndHoldsWorker() throws Exception {
    var front = initialized();
    var first = front.compile();
    String carried = notification("textDocument/didChange", "{}");
    front.send(carried);
    first.exit();
    first.awaitDestroyed();
    String later = notification("textDocument/didSave", "{}");
    front.send(later);
    front.send(request("1", "ae/tool/list", ""));
    var second = front.compile();
    assertEquals("begin initialized", front.take(second));
    assertEquals(carried, front.take(second));
    assertEquals("activate", front.take(second));
    second.awaitOutputHandled();
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    assertEquals(later, front.take(second));
    var _ = front.ask(second);
    assertEquals(1, front.children.of(Launcher.Role.WORKER).size());
  }

  @Test
  void heldWorkerWaitsForRealReplayAfterReplacementExits() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("1", "ae/tool/list", ""));
    second.exit();
    second.awaitDestroyed();
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());

    front.send(request("2", "textDocument/hover", "{}"));
    var third = front.compile();
    assertEquals("begin initialized", front.take(third));
    assertEquals(notification("textDocument/didChange", "{}"), front.take(third));
    assertEquals("activate", front.take(third));
    third.awaitOutputHandled();
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(third));
    var worker = front.children.awaitFirst(Launcher.Role.WORKER);
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
    assertEquals(List.of(worker), front.children.of(Launcher.Role.WORKER));
    assertEquals(3, front.children.of(Launcher.Role.COMPILE).size());
  }

  @Test
  void interruptionAtActivationRebuildsTheFence() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    assertEquals("begin initialized", front.take(second));
    assertEquals("activate", front.take(second));
    second.exit();
    second.awaitDestroyed();
    front.send(notification("textDocument/didSave", "{}"));
    front.send(request("1", "textDocument/hover", "{}"));
    var third = front.compile();
    assertEquals("begin initialized", front.take(third));
    assertEquals("activate", front.take(third));
    assertEquals(notification("textDocument/didSave", "{}"), front.take(third));
    assertEquals(request("1", "textDocument/hover", "{}"), front.take(third));
  }

  private static final long BOUND = 1000;
  private static final Duration LIMIT = Duration.ofSeconds(5);

  private static String error(String id, int code, String message) {
    return "{\"error\":{\"code\":"
        + code
        + ",\"message\":\""
        + message
        + "\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  private static String stopped(String id, String message, String reason) {
    return "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\""
        + reason
        + "\"},\"message\":\""
        + message
        + "\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  private static String compileStopped(String reason, long seconds, String versions) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"ae/compile/stopped\",\"params\":{\"reason\":\""
        + reason
        + "\",\"seconds\":"
        + seconds
        + ",\"versions\":"
        + versions
        + "}}";
  }

  /// A front initialized with a compile limit of five seconds, its first compile process begun.
  private static Front initialized() throws Exception {
    var front = new Front(BOUND);
    front.send(
        request(
            "\"init\"",
            "initialize",
            "{\"rootUri\":\"file:///site\",\"initializationOptions\":{\"ae\":{\"serve\":{\"compileLimit\":"
                + LIMIT.toSeconds()
                + "}}}}"));
    front.send(notification("initialized", "{}"));
    front.take(front.compile());
    front.take(front.compile());
    front.read();
    return front;
  }

  private static JsonObject buffer(String path, int version) {
    return new JsonObject(
        Map.of(
            "path", new JsonString(path),
            "text", new JsonString("text " + version),
            "version", new JsonInteger(version)));
  }

  private static String json(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  /// The seed of the begin a compile process takes first.
  private static String seed(Front front, FakeChildren.FakeChild child) throws Exception {
    return json(((Delivery.Begin) front.delivery(child)).seed());
  }

  /// Ends the first compile process at the limit with a compile of inputs of identity `aaa`
  /// running, and returns the process that takes its place.
  private static FakeChildren.FakeChild pastTheLimit(Front front) throws Exception {
    front.compile().channel().compileStarted(1, Map.of("a.ae", 1), "aaa");
    front.awaitTimers(LIMIT, 1);
    front.fire(LIMIT);
    return front.compile();
  }

  // The compile limit and the blocked identity.

  @Test
  void reviewerHeldWorkerBodiesStillObeyTheDestinationBound() throws Exception {
    var front = initialized();
    pastTheLimit(front);
    front.send(notification("textDocument/didSave", "{}"));
    front.send(request("77", "ae/tool/begin", "{\"padding\":\"" + "x".repeat(1000) + "\"}"));

    assertTrue(
        front.waiting().contains(stopped("77", "Worker stopped", "overflow")),
        front.waiting().toString());
  }

  @Test
  void reviewerLastAcceptedResyncBufferDoesNotLeaveTheFrontWaitingAfterRestart() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 1));
    front.send("not json");
    assertEquals("unreadable", front.take(first));
    first.channel().resynchronizationTakenWaiting();
    String change =
        notification(
            "textDocument/didChange",
            "{\"textDocument\":{\"uri\":\"file:///site/a.ae\",\"version\":2},"
                + "\"contentChanges\":[{\"text\":\"text 2\"}]}");
    front.send(change);
    assertEquals(change, front.take(first));
    first.channel().accepted(buffer("a.ae", 2));
    first.exit();
    first.awaitDestroyed();

    front.send(request("1", "textDocument/hover", "{}"));
    var second = front.compile();
    assertTrue(seed(front, second).startsWith("{\"awaiting\":[],"));
    assertEquals(change, front.take(second));
    assertEquals("activate", front.take(second));
    assertEquals(request("1", "textDocument/hover", "{}"), front.take(second));
    var idle = front.ask(second);
    assertFalse(idle.isDone());
    front.send(request("2", "ae/tool/list", ""));

    assertFalse(
        front.waiting().stream().anyMatch(message -> message.contains("Content modified")),
        front.waiting().toString());
    assertEquals(1, front.children.of(Launcher.Role.WORKER).size());
    String hover = request("3", "textDocument/hover", "{}");
    front.send(hover);
    assertEquals(hover, Front.within(idle::get));
  }

  @Test
  void acceptingOneBufferKeepsTheOtherBufferWaiting() throws Exception {
    var front = initialized();
    var compile = front.compile();
    compile.channel().accepted(buffer("a.ae", 1));
    compile.channel().accepted(buffer("b.ae", 1));
    front.send("not json");
    assertEquals("unreadable", front.take(compile));
    compile.channel().resynchronizationTakenWaiting();
    compile.channel().accepted(buffer("a.ae", 2));
    var _ = front.ask(compile);
    front.send(request("2", "ae/tool/list", ""));

    assertTrue(front.waiting().stream().anyMatch(message -> message.contains("Content modified")));
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
  }

  @Test
  void resynchronizationRefusesRequestsBeforeQueuedJobAndHeldChanges() throws Exception {
    var front = initialized();
    var compile = front.compile();
    compile.channel().accepted(buffer("a.ae", 1));
    front.send(request("70", "ae/job/start", "{}"));
    front.send("not json");
    front.send(request("71", "ae/tool/list", ""));
    front.send(request("72", "ae/job/list", ""));
    assertEquals("unreadable", front.take(compile));
    compile.channel().resynchronizationTakenWaiting();
    compile.awaitOutputHandled();
    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("73", "ae/tool/begin", "{}"));
    front.send(request("74", "ae/job/start", "{}"));
    front.send(move("1", "corner", 0));

    for (String id : List.of("71", "72", "73", "74")) {
      assertTrue(front.waiting().contains(error(id, -32801, "Content modified")), id);
    }
    var worker = front.worker();
    front.take(worker);
    assertEquals(request("70", "ae/job/start", "{}"), front.take(worker));
    var idle = front.ask(worker);
    assertFalse(idle.isDone());
    // The taken start can still be cancelled. A wrongly forwarded move would arrive first.
    String cancel = notification("$/cancelRequest", "{\"id\":70}");
    front.send(cancel);
    assertEquals(cancel, Front.within(idle::get));
  }

  @Test
  void resynchronizationRefusesJobRequestsBeforeHoldingWithoutAQueuedJob() throws Exception {
    var front = initialized();
    var compile = front.compile();
    compile.channel().accepted(buffer("a.ae", 1));
    front.send("not json");
    front.send(request("71", "ae/job/list", ""));
    assertEquals("unreadable", front.take(compile));
    compile.channel().resynchronizationTakenWaiting();
    compile.awaitOutputHandled();
    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("72", "ae/job/start", "{}"));

    assertTrue(
        front.waiting().contains(error("71", CONTENT_MODIFIED_ERROR_CODE, "Content modified")));
    assertTrue(
        front.waiting().contains(error("72", CONTENT_MODIFIED_ERROR_CODE, "Content modified")));
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
  }

  @Test
  void waitingDocumentsTakePriorityOverAnAnsweredStartUntilTextIsAccepted(@TempDir Path site)
      throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(BOUND, ledger);
      var compile = front.compile();
      compile.channel().accepted(buffer("a.ae", FIRST_BUFFER_VERSION));
      front.send(request("70", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      String job = "a".repeat(JOB_IDENTIFIER_LENGTH);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(JOB_CHANNEL_ID), job);
        return null;
      });
      front.reply(worker, "{\"id\":70,\"jsonrpc\":\"2.0\",\"result\":{\"job\":\"" + job + "\"}}");
      front.await(ONE_EXPECTED_MESSAGE);
      front.send("not json");
      assertEquals("unreadable", front.take(compile));
      compile.channel().resynchronizationTakenWaiting();
      front.reply(compile, "{\"id\":74,\"jsonrpc\":\"2.0\",\"result\":null}");
      assertEquals(
          "{\"id\":74,\"jsonrpc\":\"2.0\",\"result\":null}",
          front.awaitLast("{\"id\":74,\"jsonrpc\":\"2.0\",\"result\":null}").getLast());
      front.send(request("71", "ae/tool/list", ""));
      front.send(request("72", "ae/tool/begin", "{}"));
      assertTrue(front.waiting().contains(error("71", -32801, "Content modified")));
      assertTrue(front.waiting().contains(error("72", -32801, "Content modified")));

      compile.channel().accepted(buffer("a.ae", SECOND_BUFFER_VERSION));
      String hover = request("75", "textDocument/hover", "{}");
      front.send(hover);
      assertEquals(hover, front.take(compile));
      front.reply(compile, "{\"id\":75,\"jsonrpc\":\"2.0\",\"result\":null}");
      assertEquals(
          "{\"id\":75,\"jsonrpc\":\"2.0\",\"result\":null}",
          front.awaitLast("{\"id\":75,\"jsonrpc\":\"2.0\",\"result\":null}").getLast());
      front.send(request("73", "ae/tool/list", ""));
      String refused =
          "{\"error\":{\"code\":-32803,\"data\":{\"job\":\""
              + job
              + "\"},\"message\":\"Job running\"},\"id\":73,\"jsonrpc\":\"2.0\"}";
      assertEquals(refused, front.awaitLast(refused).getLast());
      front.router.finish();
    }
  }

  @Test
  void reviewerAQueuedJobStartStillRefusesToolsImmediatelyWhileCompileChangesWait()
      throws Exception {
    var front = initialized();
    front.send(request("77", "ae/job/start", "{}"));
    pastTheLimit(front);
    front.send(notification("textDocument/didSave", "{}"));
    front.send(request("78", "ae/tool/list", ""));

    assertTrue(
        front.waiting().stream().anyMatch(message -> message.contains("Job running")),
        front.waiting().toString());
  }

  @Test
  void heldMovesCoalesceButARequestOfTheirSessionIsABarrier() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    String first = move("1", "corner", 0);
    String newer = first.replace("[0,0,0]", "[1,0,0]");
    String last = first.replace("[0,0,0]", "[2,0,0]");
    String barrier = request("9", "ae/tool/insert", "{\"session\":\"1\"}");
    front.send(first);
    front.send(newer);
    front.send(barrier);
    front.send(last);
    front.take(second);
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    var worker = front.worker();
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(newer, front.take(worker));
    assertEquals(barrier, front.take(worker));
    assertEquals(last, front.take(worker));
  }

  @Test
  void aHeldStartRefusesToolsAndMovesUntilCancelled() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.send(request("77", "ae/job/start", "{}"));
    front.send(request("78", "ae/tool/list", ""));
    front.send(move("1", "corner", 0));
    front.send(notification("$/cancelRequest", "{\"id\":77}"));
    front.send(request("79", "ae/tool/list", ""));
    assertTrue(front.waiting().stream().anyMatch(message -> message.contains("Job running")));
    assertTrue(front.waiting().stream().anyMatch(message -> message.contains("Request cancelled")));
    front.take(second);
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    var worker = front.worker();
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("79", "ae/tool/list", ""), front.take(worker));
    var idle = front.ask(worker);
    assertFalse(idle.isDone());
    String list = request("80", "ae/tool/list", "");
    front.send(list);
    assertEquals(list, Front.within(idle::get));
  }

  @Test
  void overflowAnswersRequestsInBothPartsOfTheWorkerQueue() throws Exception {
    var front = initialized();
    front.send(request("1", "ae/job/list", "{\"padding\":\"" + "x".repeat(300) + "\"}"));
    pastTheLimit(front);
    front.send(request("2", "ae/job/list", "{\"padding\":\"" + "x".repeat(300) + "\"}"));
    front.send(request("3", "ae/job/list", "{\"padding\":\"" + "x".repeat(300) + "\"}"));

    assertTrue(front.waiting().contains(stopped("1", "Worker stopped", "overflow")));
    assertTrue(front.waiting().contains(stopped("2", "Worker stopped", "overflow")));
    assertTrue(front.waiting().contains(stopped("3", "Worker stopped", "overflow")));
  }

  @Test
  void theFirstCompileProcessWaitsForInitializeBeforeItsBegin() throws Exception {
    var front = new Front(BOUND);
    var first = front.ask(front.compile());

    assertFalse(first.isDone());
    front.send(request("1", "initialize", "{\"rootUri\":\"file:///site\"}"));

    assertEquals("begin", Front.within(first::get));
  }

  @Test
  void aCompilePastTheLimitEndsTheProcessNamesItsVersionsAndBlocksTheIdentityOfItsInputs()
      throws Exception {
    var front = initialized();
    var first = front.compile();
    // Run 1 is superseded by run 2 and still in a lowerer; the limit ends it, not run 2.
    first.channel().compileStarted(1, Map.of("a.ae", 1), "aaa");
    first.channel().compileStarted(2, Map.of("a.ae", 2), "bbb");
    front.send(request("1", "ae/elements", ""));
    front.awaitTimers(LIMIT, 2);

    front.fire(LIMIT);

    assertTrue(first.destroyed());
    assertEquals(
        List.of(
            stopped("1", "Compile stopped", "time_limit"),
            compileStopped("time_limit", 5, "{\"a.ae\":1}")),
        front.waiting());
    var second = front.compile();
    assertTrue(seed(front, second).contains("\"blocked\":\"aaa\""));
  }

  @Test
  void aCompileThatEndedBeforeTheLimitEndsNothing() throws Exception {
    var front = initialized();
    front.compile().channel().compileStarted(1, Map.of(), "aaa");
    front.compile().channel().compileEnded(1);
    front.compile().awaitOutputHandled();
    front.awaitTimers(LIMIT, 1);

    front.fire(LIMIT);

    assertFalse(front.compile().destroyed());
    assertEquals(List.of(), front.waiting());
  }

  @Test
  void aCompileClockDoesNothingAfterTheSessionEnds() throws Exception {
    var front = initialized();
    var compile = front.compile();
    compile.channel().compileStarted(1, Map.of(), "aaa");
    front.awaitTimers(LIMIT, 1);
    front.router.clientEnded();

    front.fire(LIMIT);

    assertFalse(compile.destroyed());
    assertEquals(List.of(), front.waiting());
  }

  @Test
  void aFailedReplacementEndsTheSessionWithoutStartingAHeldWorker() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    assertEquals("begin initialized", front.take(second));
    front.send(request("1", "ae/tool/list", ""));
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
    second.channel().compileStarted(2, Map.of(), "bbb");
    front.awaitTimers(LIMIT, 1);
    front.children.refuseNextCompile();

    front.fire(LIMIT);

    assertTrue(front.router.end().isCompletedExceptionally());
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
  }

  @Test
  void aWorkerReportCannotStartAClockForAnAbsentCompileProcess() throws Exception {
    var front = initialized();
    front.send(request("1", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("1", "ae/tool/list", ""), front.take(front.worker()));
    front.compile().exit();
    front.read();

    // The internal pipe accepts this report from either child, even though only compiles emit it.
    front.worker().channel().compileStarted(1, Map.of(), "aaa");
    front.worker().awaitOutputHandled();
    front.fire(LIMIT);

    assertEquals(1, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals(List.of(), front.waiting());
  }

  @Test
  void theClockOfAnEndedProcessEndsNotTheOneThatTookItsPlace() throws Exception {
    var front = initialized();
    front.compile().channel().compileStarted(1, Map.of(), "aaa");
    front.awaitTimers(LIMIT, 1);
    front.send("x".repeat((int) BOUND + 1));
    var second = front.compile();
    second.channel().compileStarted(1, Map.of(), "bbb");
    front.awaitTimers(LIMIT, 2);

    front.fireOldest(LIMIT);

    assertFalse(second.destroyed());
  }

  @Test
  void aCompileWhoseInputsCouldNotBeReadBlocksNoIdentity() throws Exception {
    var front = initialized();
    front.compile().channel().compileStarted(1, Map.of("a.ae", 1));
    front.awaitTimers(LIMIT, 1);

    front.fire(LIMIT);

    assertTrue(seed(front, front.compile()).contains("\"blocked\":null"));
  }

  @Test
  void whileBlockedAMessageForTheWorkerWaitsForTheChangesBeforeItAndKeepsItsOrder()
      throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.read();

    front.send(request("1", "ae/tool/list", ""));
    front.send(move("1", "corner", 0));
    front.send(request("2", "ae/job/list", ""));
    front.send(notification("$/cancelRequest", "{\"id\":2}"));
    assertEquals(
        List.of(
            "{\"error\":{\"code\":-32800,\"message\":\"Request cancelled\"},\"id\":2,\"jsonrpc\":\"2.0\"}"),
        front.waiting());
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
    // The new process acts on its seed and asks for more, which settles it.
    front.take(second);
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    var worker = front.worker();
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
    assertEquals(move("1", "corner", 0), front.take(worker));
  }

  @Test
  void heldRequestsReleaseAsTheirOwnChangesSettle() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    front.send(notification("textDocument/didChange", "{}"));
    assertEquals(notification("textDocument/didChange", "{}"), front.take(second));
    front.send(request("1", "ae/tool/list", ""));
    front.send(notification("textDocument/didSave", "{}"));
    front.send(request("2", "ae/job/list", ""));

    assertEquals(notification("textDocument/didSave", "{}"), front.take(second));
    var worker = front.children.awaitFirst(Launcher.Role.WORKER);
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
    var later = front.ask(worker);
    assertFalse(later.isDone());
    // A queued cancellation proves the second request has not been handed despite the ask.
    front.send(notification("$/cancelRequest", "{\"id\":2}"));
    assertEquals(error("2", -32800, "Request cancelled"), front.waiting().getLast());
    front.send(request("2", "ae/job/list", ""));
    var _ = front.ask(second);
    assertEquals(request("2", "ae/job/list", ""), Front.within(later::get));
  }

  @Test
  void whileBlockedEachDocumentChangeHoldsAWorkerRequestUntilItSettles() throws Exception {
    for (String method :
        List.of(
            "textDocument/didOpen",
            "textDocument/didChange",
            "textDocument/didClose",
            "textDocument/didSave",
            "workspace/didChangeWatchedFiles")) {
      var front = initialized();
      var second = pastTheLimit(front);
      front.take(second);
      assertEquals("activate", front.take(second));
      var change = front.ask(second);
      front.send(notification(method, "{}"));
      assertEquals(notification(method, "{}"), Front.within(change::get));
      front.send(request("1", "ae/tool/list", ""));
      assertEquals(List.of(), front.children.of(Launcher.Role.WORKER), method);

      var _ = front.ask(second);
      var worker = front.worker();
      assertEquals("retained none blocked", front.take(worker));
      assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
    }
  }

  @Test
  void whileBlockedAnUnrelatedNotificationDoesNotHoldAWorkerRequest() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    var notification = front.ask(second);
    front.send(notification("custom/other", "{}"));
    assertEquals(notification("custom/other", "{}"), Front.within(notification::get));

    front.send(request("1", "ae/tool/list", ""));
    assertEquals(1, front.children.of(Launcher.Role.WORKER).size());
    var worker = front.worker();
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void aWorkerHearsWhenTheCompileProcessReportsInputsOfAnotherIdentity() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);
    // Every change before it has settled, so the request waits for none.
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    second.channel().unblocked();
    second.awaitOutputHandled();
    front.send(request("2", "ae/tool/list", ""));

    assertEquals("retained none", front.take(worker));
    front.send("x".repeat((int) BOUND + 1));
    assertTrue(seed(front, front.compile()).contains("\"blocked\":null"));
  }

  @Test
  void aWorkerThatHeardNothingBlockedHearsTheBlockOfACompilePastTheLimit() throws Exception {
    var front = initialized();
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    assertEquals("retained none", front.take(worker));
    front.take(worker);
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    front.send(request("2", "ae/tool/list", ""));

    assertEquals("retained none blocked", front.take(worker));
  }

  @Test
  void aMessageThatComesAfterAHeldOneWaitsBehindItEvenOnceNothingBlocks() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    front.send(request("1", "ae/tool/list", ""));
    // The process no longer blocks, but has not asked past its seed, so request 1 still waits.
    second.channel().unblocked();
    second.awaitOutputHandled();

    front.send(request("2", "ae/tool/list", ""));
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    var worker = front.worker();
    front.take(worker);
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
    assertEquals(request("2", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void whatWaitedForAProcessThatEndedUnbegunGoesOnWhenNothingIsLeftToSettle() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.send(request("1", "ae/tool/list", ""));
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));

    // The new process ends before it takes its seed, and no change waits in its queue.
    second.exit();

    var worker = front.children.awaitFirst(Launcher.Role.WORKER);
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void whileBlockedAMessageForTheWorkerWaitsForAContextSentBeforeIt() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    var context = front.ask(second);
    front.send(request("0", "ae/tool/list", ""));
    var worker = front.worker();
    assertEquals("retained none blocked", front.take(worker));
    front.take(worker);
    // The worker waits for its next input, so a message that is not held reaches it at once.
    var next = front.ask(worker);

    // A context selects other stored files, so the inputs it gives may no longer be blocked.
    front.send(request("1", "ae/setContext", "{\"snapshot\":null}"));
    front.send(request("2", "ae/tool/list", ""));
    assertEquals(request("1", "ae/setContext", "{\"snapshot\":null}"), Front.within(context::get));
    second.channel().unblocked();
    var _ = front.ask(second);

    assertEquals("retained none", Front.within(next::get));
  }

  @Test
  void aBodyHandedOnPastARequestTheStopAnsweredWaitsOnlyUntilItSettles() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    // A context ahead of the body is answered by the stop, so the body moves up the queue.
    front.send(request("2", "ae/setContext", "{\"snapshot\":null}"));
    front.send("not json");
    first.exit();
    first.awaitDestroyed();
    front.send(request("3", "textDocument/hover", "{}"));
    var second = front.compile();
    front.take(second);
    assertEquals("unreadable", front.take(second));
    // No document was open, so none waits once the body is acted on.
    second.channel().resynchronizationTakenDone();
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    front.send(request("4", "ae/tool/list", ""));

    var worker = front.worker();
    front.take(worker);
    assertEquals(request("4", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void withNothingBlockedOrWaitingAMessageForTheWorkerWaitsForNoChange() throws Exception {
    var front = initialized();

    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("1", "ae/tool/list", ""));

    var worker = front.worker();
    front.take(worker);
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void aReplacementSeedDoesNotMakeDocumentsWaitForText() throws Exception {
    var front = initialized();
    front.compile().exit();
    assertEquals(compileStopped("exited", LIMIT.toSeconds(), "{}"), front.read());
    front.send(request("1", "textDocument/hover", "{}"));
    var second = front.compile();
    assertEquals("begin initialized", front.take(second));
    assertEquals("activate", front.take(second));
    var _ = front.ask(second);

    front.send(request("2", "ae/tool/list", ""));

    assertFalse(front.children.of(Launcher.Role.WORKER).isEmpty());
    var worker = front.worker();
    front.take(worker);
    assertEquals(request("2", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void aHeldMessageStartsACompileProcessWhenTheLastEndedByItself() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.send(notification("textDocument/didChange", "{}"));
    second.exit();
    second.awaitDestroyed();
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());

    // The change waits in the compile queue; only a process can settle it.
    front.send(request("1", "ae/tool/list", ""));

    assertEquals(3, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals("begin initialized", front.take(front.compile()));
    assertEquals(notification("textDocument/didChange", "{}"), front.take(front.compile()));
  }

  @Test
  void aHeldMessageWaitsForAChangeCarriedBehindAReplacementSeed() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    front.send(notification("textDocument/didChange", "{}"));
    assertEquals(notification("textDocument/didChange", "{}"), front.take(second));
    front.send(request("1", "ae/tool/list", ""));
    second.exit();
    second.awaitDestroyed();
    front.send(request("2", "textDocument/hover", "{}"));
    var third = front.compile();
    assertEquals("begin initialized", front.take(third));
    assertEquals(notification("textDocument/didChange", "{}"), front.take(third));
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
    assertEquals("activate", front.take(third));
    var _ = front.ask(third);
    assertEquals("retained none blocked", front.take(front.worker()));
    assertEquals(request("1", "ae/tool/list", ""), front.take(front.worker()));
  }

  @Test
  void cancellingTheOnlyUnsettledContextReleasesTheHeldRequest() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    var hover = front.ask(second);
    front.send(request("9", "textDocument/hover", "{}"));
    assertEquals(request("9", "textDocument/hover", "{}"), Front.within(hover::get));
    front.send(request("1", "ae/setContext", "{\"snapshot\":null}"));
    front.send(request("5", "ae/tool/list", ""));
    front.send(notification("$/cancelRequest", "{\"id\":1}"));

    assertFalse(front.children.of(Launcher.Role.WORKER).isEmpty());
    var worker = front.worker();
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("5", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void aContextCancelledInTheQueueHoldsNothingBack() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.take(second);
    assertEquals("activate", front.take(second));
    front.send(notification("textDocument/didChange", "{}"));
    // The process asks again, which settles its seed and hands it the change.
    CompletableFuture<String> change = front.takeLater(second);
    assertEquals(notification("textDocument/didChange", "{}"), Front.within(change::get));
    front.send(request("1", "ae/setContext", "{\"snapshot\":null}"));
    front.send(notification("textDocument/didSave", "{}"));
    front.send(request("5", "ae/tool/list", ""));

    front.send(notification("$/cancelRequest", "{\"id\":1}"));
    CompletableFuture<String> save = front.takeLater(second);
    assertEquals(notification("textDocument/didSave", "{}"), Front.within(save::get));
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
    var _ = front.ask(second);

    var worker = front.worker();
    front.take(worker);
    assertEquals(request("5", "ae/tool/list", ""), front.take(worker));
  }

  // The changes a stop hands on.

  @Test
  void aStopHandsTheNextProcessTheChangesItHadNotActedOnInOrderAndDropsTheRest() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    List<String> changes =
        List.of(
            notification("textDocument/didOpen", "{}"),
            notification("textDocument/didChange", "{}"),
            notification("textDocument/didClose", "{}"),
            notification("workspace/didChangeWatchedFiles", "{}"),
            notification("textDocument/didSave", "{}"));
    front.send(changes.get(0));
    front.send(notification("custom/other", "{}"));
    front.send(changes.get(1));
    front.send(request("2", "textDocument/hover", "{}"));
    front.send("not json");
    front.send(changes.get(2));
    front.send(changes.get(3));
    front.send(changes.get(4));

    first.exit();
    first.awaitDestroyed();
    front.send(request("3", "textDocument/hover", "{}"));

    var second = front.compile();
    assertEquals("begin initialized", front.take(second));
    assertEquals(changes.get(0), front.take(second));
    assertEquals(changes.get(1), front.take(second));
    assertEquals("unreadable", front.take(second));
    assertEquals(changes.get(2), front.take(second));
    assertEquals(changes.get(3), front.take(second));
    assertEquals(changes.get(4), front.take(second));
    assertEquals("activate", front.take(second));
    assertEquals(request("3", "textDocument/hover", "{}"), front.take(second));
  }

  @Test
  void theChangeAProcessWasHandedIsHandedAgainUnlessItAskedPastIt() throws Exception {
    var front = initialized();
    var first = front.compile();
    String change = notification("textDocument/didChange", "{\"n\":1}");
    String settled = notification("textDocument/didChange", "{\"n\":2}");
    front.send(settled);
    front.take(first);
    front.send(change);
    // Asking past the first change settles it; the second is handed and not asked past.
    assertEquals(change, Front.within(front.takeLater(first)::get));

    first.exit();
    first.awaitDestroyed();
    front.send(request("1", "textDocument/hover", "{}"));

    var second = front.compile();
    assertEquals("begin initialized", front.take(second));
    assertEquals(change, front.take(second));
    assertEquals("activate", front.take(second));
    assertEquals(request("1", "textDocument/hover", "{}"), front.take(second));
  }

  @Test
  void anOverflowBeforeInitializeTellsTheClientNothing() throws Exception {
    var front = new Front(BOUND);

    front.send("x".repeat((int) BOUND + 1));

    assertEquals(
        List.of(
            "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}"),
        front.waiting());
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
  }

  // What the front keeps for the next process.

  /// A checkpoint without a compile number still has its complete required content.
  static JsonObject checkpoint(String id) {
    return new JsonObject(
        Map.of(
            "id", new JsonString(id),
            "format", new JsonInteger(1),
            "versions", new JsonObject(Map.of()),
            "sources", new JsonObject(Map.of()),
            "elements", new JsonArray(List.of())));
  }

  @Test
  void unsupportedCheckpointsCannotReplaceRetainedDataOrSupplyToolBindings() {
    var publication = new RetainedPublication();
    var valid = checkpoint("A");
    publication.retain(1, "A", valid, RetainedPublication.CheckpointKind.BOUND);
    for (boolean old : List.of(true, false)) {
      var fields = new java.util.LinkedHashMap<>(checkpoint("B").members());
      if (old) fields.put("format", new JsonInteger(0));
      else fields.remove("format");
      var invalid = new JsonObject(fields);
      assertThrows(IllegalArgumentException.class, () -> ToolBinding.read(invalid));
      assertThrows(
          IllegalArgumentException.class,
          () -> publication.retain(2, "B", invalid, RetainedPublication.CheckpointKind.BOUND));
      assertEquals(1, publication.compile());
    }
  }

  @Test
  void preparedCheckpointIsCommittedAndItsNumberIsReserved() throws Exception {
    var front = initialized();
    var first = front.compile();
    var members = new java.util.LinkedHashMap<>(checkpoint("B").members());
    members.put("compile", new JsonInteger(2));
    var retained = new JsonObject(members);

    first.channel().prepareBound(2, "B", retained);
    first.exit();
    first.awaitDestroyed();
    front.send(request("2", "textDocument/hover", "{}"));
    String restored = seed(front, front.compile());
    var parsed =
        (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
    var restoredSeed = (JsonObject) parsed.value();
    assertEquals(retained, restoredSeed.members().get("retained"));
    assertEquals(new JsonInteger(2), restoredSeed.members().get("compile"));
  }

  @Test
  void seedResourceUsesCapturedVersionsAndStaysIdle() throws Exception {
    var front = initialized();
    var first = front.compile();
    var members = new java.util.LinkedHashMap<>(checkpoint("A").members());
    members.put("compile", new JsonInteger(1));
    var retained = new JsonObject(members);
    first.channel().prepareBound(1, "A", retained);
    first.channel().accepted(buffer("a.ae", 9));
    var context = new JsonObject(Map.of("generation", new JsonInteger(4)));
    first.channel().context(context);
    first.channel().resynchronizing();
    first.exit();
    first.awaitDestroyed();
    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("3", "ae/tool/list", ""));
    front.send(request("1", "textDocument/hover", "{}"));
    front.send(request("4", "textDocument/hover", "{}"));
    var replacement = front.compile();
    String restored = seed(front, replacement);
    assertTrue(restored.contains("text 9"));
    var parsed =
        (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
    var restoredSeed = (JsonObject) parsed.value();
    assertEquals(retained, restoredSeed.members().get("retained"));
    assertEquals(context, restoredSeed.members().get("context"));
    assertEquals(
        new JsonArray(List.of(new JsonString("a.ae"))), restoredSeed.members().get("awaiting"));
    replacement.report(Controls.inputResourceFailed());
    replacement.awaitOutputHandled();

    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals(
        1,
        java.util.Collections.frequency(
            front.waiting(), stopped("1", "Compile stopped", "resource")));
    assertEquals(
        1,
        java.util.Collections.frequency(
            front.waiting(), stopped("4", "Compile stopped", "resource")));
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    assertEquals(
        1,
        java.util.Collections.frequency(front.waiting(), error("3", -32801, "Content modified")));
    assertEquals(
        1,
        java.util.Collections.frequency(
            front.waiting(), compileStopped("resource", 5, "{\"a.ae\":9}")));
    front.send(request("2", "textDocument/hover", "{}"));
    assertEquals(3, front.children.of(Launcher.Role.COMPILE).size());
    var next = front.compile();
    assertEquals(
        restoredSeed,
        ((ReadResult.Accepted)
                CanonicalJson.read(seed(front, next).getBytes(StandardCharsets.UTF_8)))
            .value());
    next.report(Controls.inputResourceFailed());
    next.awaitOutputHandled();
    assertEquals(3, front.children.of(Launcher.Role.COMPILE).size());
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
  }

  @Test
  void heldWorkerWaitsThroughSeedResourceFailure() throws Exception {
    var front = initialized();
    var second = pastTheLimit(front);
    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("1", "ae/tool/list", ""));
    seed(front, second);
    second.report(Controls.inputResourceFailed());
    second.awaitOutputHandled();
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    assertFalse(front.waiting().stream().anyMatch(message -> message.contains("\"id\":1")));

    front.send(request("2", "textDocument/hover", "{}"));
    var third = front.compile();
    seed(front, third);
    assertEquals(notification("textDocument/didChange", "{}"), front.take(third));
    assertEquals("activate", front.take(third));
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(third));
    var worker = front.children.awaitFirst(Launcher.Role.WORKER);
    assertEquals("retained none blocked", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void inputResourceOutsideSeedIsExited() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.report(Controls.inputResourceFailed());
    first.awaitOutputHandled();
    assertTrue(first.destroyed());
    assertTrue(front.waiting().contains(compileStopped("exited", 5, "{}")));
  }

  @Test
  void blockedSeedFeederResourceReportWins() throws Exception {
    var front = initialized();
    var first = front.compile();
    first
        .channel()
        .accepted(
            new JsonObject(
                Map.of(
                    "path", new JsonString("a.ae"),
                    "version", new JsonInteger(9),
                    "text", new JsonString("x".repeat(20000)))));
    first.exit();
    assertEquals(compileStopped("exited", 5, "{\"a.ae\":9}"), front.read());
    assertTrue(front.waiting().isEmpty());
    var race = new FakeChildren.SeedRace();
    front.children.raceNextCompile(race);
    front.send(request("1", "textDocument/hover", "{}"));
    var replacement = front.compile();
    var taking = front.takeLater(replacement);
    try {
      assertTrue(race.full.await(5, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(race.pumping.await(5, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(race.draining.await(5, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(front.waiting().isEmpty());
      race.pump.countDown();
      var announcement = compileStopped("resource", 5, "{\"a.ae\":9}");
      front.awaitLast(announcement);
      assertEquals(1, java.util.Collections.frequency(front.waiting(), announcement));
      assertEquals(
          1,
          java.util.Collections.frequency(
              front.waiting(), stopped("1", "Compile stopped", "resource")));
      assertFalse(front.waiting().stream().anyMatch(message -> message.contains("\"exited\"")));
      assertTrue(replacement.destroyed());
      assertFalse(taking.isDone());
    } finally {
      race.pump.countDown();
      race.drain.countDown();
      front.router.finish();
      taking.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }
    assertEquals(2, front.waiting().size());
  }

  @Test
  void disconnectedSeedInputReleasesBlockedFeederAndDrain() throws Exception {
    var front = initialized();
    var first = front.compile();
    first
        .channel()
        .accepted(
            new JsonObject(
                Map.of(
                    "path", new JsonString("a.ae"),
                    "version", new JsonInteger(9),
                    "text", new JsonString("x".repeat(20000)))));
    first.exit();
    assertEquals(compileStopped("exited", 5, "{\"a.ae\":9}"), front.read());
    assertTrue(front.waiting().isEmpty());
    var race = new FakeChildren.SeedRace();
    front.children.raceNextCompile(race);
    front.send(request("1", "textDocument/hover", "{}"));
    var replacement = front.compile();
    var taking = front.takeLater(replacement);
    try {
      assertTrue(race.full.await(5, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(race.pumping.await(5, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(race.draining.await(5, java.util.concurrent.TimeUnit.SECONDS));
      replacement.disconnectInput();
      var announcement = compileStopped("exited", 5, "{\"a.ae\":9}");
      front.awaitLast(announcement);
      assertEquals(1, java.util.Collections.frequency(front.waiting(), announcement));
      assertEquals(
          1,
          java.util.Collections.frequency(
              front.waiting(), stopped("1", "Compile stopped", "exited")));
      assertTrue(replacement.destroyed());
      race.pump.countDown();
      race.drain.countDown();
      assertEquals("end", taking.get(5, java.util.concurrent.TimeUnit.SECONDS));
      // EOF reaches the pipe before the pump calls ended. Join it before counting notices.
      Thread pump = race.pumpAtEof.get(5, TimeUnit.SECONDS);
      assertTrue(pump.join(Duration.ofSeconds(5)));
      front.router.finish();
      assertEquals(2, front.waiting().size());
    } finally {
      race.pump.countDown();
      race.drain.countDown();
      front.router.finish();
      taking.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }
  }

  @Test
  void inputResourceRejectsInitialQueuedAndSettledStarting() throws Exception {
    var initial = new Front(BOUND);
    initial.send(request("\"init\"", "initialize", "{\"rootUri\":\"file:///site\"}"));
    var original = initial.compile();
    initial.take(original);
    original.report(Controls.inputResourceFailed());
    original.awaitOutputHandled();
    assertTrue(original.destroyed());
    assertTrue(
        initial.waiting().stream().anyMatch(message -> message.contains("\"reason\":\"exited\"")));

    var queued = initialized();
    var ended = queued.compile();
    ended.exit();
    ended.awaitDestroyed();
    queued.send(request("1", "textDocument/hover", "{}"));
    var replacement = queued.compile();
    replacement.report(Controls.inputResourceFailed());
    replacement.awaitOutputHandled();
    assertTrue(replacement.destroyed());
    assertTrue(queued.waiting().contains(compileStopped("exited", 5, "{}")));

    var settled = initialized();
    var first = settled.compile();
    first.exit();
    first.awaitDestroyed();
    settled.send(request("2", "textDocument/hover", "{}"));
    var next = settled.compile();
    seed(settled, next);
    settled.take(next);
    next.report(Controls.inputResourceFailed());
    next.awaitOutputHandled();
    assertTrue(next.destroyed());
    assertTrue(settled.waiting().contains(compileStopped("exited", 5, "{}")));
  }

  @Test
  void inputResourceRejectsWorkerAndMalformedReport() throws Exception {
    var workerFront = initialized();
    workerFront.send(request("1", "ae/tool/list", ""));
    var worker = workerFront.worker();
    worker.report(Controls.inputResourceFailed());
    worker.awaitOutputHandled();
    assertTrue(worker.destroyed());
    assertTrue(workerFront.waiting().contains(stopped("1", "Worker stopped", "exited")));

    var malformedFront = initialized();
    var original = malformedFront.compile();
    original.exit();
    original.awaitDestroyed();
    malformedFront.send(request("2", "textDocument/hover", "{}"));
    var replacement = malformedFront.compile();
    seed(malformedFront, replacement);
    var members = new java.util.LinkedHashMap<>(Controls.inputResourceFailed().members());
    members.put("unexpected", new JsonInteger(1));
    replacement.report(new JsonObject(members));
    replacement.awaitOutputHandled();
    assertTrue(replacement.destroyed());
    assertTrue(malformedFront.waiting().contains(compileStopped("exited", 5, "{}")));
  }

  @Test
  void noAutomaticRestartAfterResourceFailure() throws Exception {
    var front = initialized();
    var first = front.compile();
    var members = new java.util.LinkedHashMap<>(checkpoint("A").members());
    members.put("compile", new JsonInteger(1));
    JsonObject retained = new JsonObject(members);
    first.channel().prepareBound(1, "A", retained);
    first.channel().accepted(buffer("a.ae", 9));
    first.channel().compileStarted(2, Map.of("a.ae", 10));
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    front.send(request("2", "textDocument/hover", "{}"));
    var context = new JsonObject(Map.of("generation", new JsonInteger(4)));
    first.channel().context(context);
    first.channel().resynchronizing();
    first.channel().resourceFailed(2, "B", Map.of("a.ae", 7));
    first.awaitOutputHandled();

    assertEquals(1, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals(
        1,
        java.util.Collections.frequency(
            front.waiting(), stopped("1", "Compile stopped", "resource")));
    assertEquals(
        1,
        java.util.Collections.frequency(
            front.waiting(), stopped("2", "Compile stopped", "resource")));
    assertEquals(
        1,
        java.util.Collections.frequency(
            front.waiting(), compileStopped("resource", 5, "{\"a.ae\":7}")));

    front.send(request("3", "textDocument/hover", "{}"));
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    var replacement = front.compile();
    var parsed =
        (ReadResult.Accepted)
            CanonicalJson.read(seed(front, replacement).getBytes(StandardCharsets.UTF_8));
    var restored = (JsonObject) parsed.value();
    assertEquals(retained, restored.members().get("retained"));
    assertEquals(new JsonInteger(1), restored.members().get("compile"));
    assertTrue(json(restored).contains("text 9"));
    assertEquals(context, restored.members().get("context"));
    assertEquals(
        new JsonArray(List.of(new JsonString("a.ae"))), restored.members().get("awaiting"));
    replacement.channel().resourceFailed(2, "B", Map.of("a.ae", 9));
    replacement.awaitOutputHandled();
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
  }

  @Test
  void staleCommittedResourceReportIsAnExitedFailure() throws Exception {
    var front = initialized();
    var first = front.compile();
    var members = new java.util.LinkedHashMap<>(checkpoint("A").members());
    members.put("compile", new JsonInteger(1));
    first.channel().prepareBound(1, "A", new JsonObject(members));
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    first.channel().resourceFailed(1, "A", Map.of());
    first.awaitOutputHandled();
    assertTrue(first.destroyed());
    assertTrue(front.waiting().contains(stopped("1", "Compile stopped", "exited")));
  }

  @Test
  void workerCannotReportACompileResourceFailure() throws Exception {
    var front = initialized();
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    worker.report(Controls.resourceFailed(1, "B", Map.of()));
    worker.awaitOutputHandled();
    assertTrue(worker.destroyed());
    assertFalse(front.compile().destroyed());
    assertFalse(front.await(2).stream().anyMatch(message -> message.contains("\"resource\"")));
  }

  @Test
  void staleChildResourceReportDoesNotStopItsReplacement() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.exit();
    first.awaitDestroyed();
    front.send(request("1", "textDocument/hover", "{}"));
    var replacement = front.compile();
    var stale = Child.start(new FakeChildren(), Launcher.Role.COMPILE, BOUND, front.router);
    front.router.received(stale, new Frames.Control(Controls.resourceFailed(1, "B", Map.of())));
    front.router.received(stale, new Frames.Control(Controls.inputResourceFailed()));
    stale.end();
    assertFalse(replacement.destroyed());
    assertFalse(front.waiting().stream().anyMatch(message -> message.contains("\"resource\"")));
  }

  @Test
  void invalidPreparedCheckpointPreservesThePreviousCheckpoint() throws Exception {
    var wrongNumber = new java.util.LinkedHashMap<>(checkpoint("B").members());
    wrongNumber.put("compile", new JsonInteger(9));
    for (JsonObject invalid : List.of(checkpoint("B"), new JsonObject(wrongNumber))) {
      var front = initialized();
      var first = front.compile();
      var retainedA = checkpoint("A");
      first.channel().bound(1, "A", retainedA);
      var preparation =
          CompletableFuture.runAsync(() -> {
            try {
              first.channel().prepareBound(2, "B", invalid);
            } catch (java.io.IOException expected) {
              // The front rejects the report and closes the child pipe.
            }
          });
      preparation.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertTrue(first.destroyed());
      first.exit();
      front.send(request("2", "textDocument/hover", "{}"));
      String restored = seed(front, front.compile());
      var parsed =
          (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
      assertEquals(retainedA, ((JsonObject) parsed.value()).members().get("retained"));
    }
  }

  @Test
  void lostAcknowledgmentKeepsTheCommittedCheckpointAndNumber() throws Exception {
    var front = initialized();
    var first = front.compile();
    var members = new java.util.LinkedHashMap<>(checkpoint("B").members());
    members.put("compile", new JsonInteger(2));
    var retained = new JsonObject(members);
    first.report(Controls.prepareBound(2, "B", retained));
    first.exit();
    first.awaitDestroyed();

    assertEquals(1, front.children.of(Launcher.Role.COMPILE).size());
    front.send(request("2", "textDocument/hover", "{}"));
    String restored = seed(front, front.compile());
    var parsed =
        (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
    var restoredSeed = (JsonObject) parsed.value();
    assertEquals(retained, restoredSeed.members().get("retained"));
    assertEquals(new JsonInteger(2), restoredSeed.members().get("compile"));
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    var next = new java.util.LinkedHashMap<>(checkpoint("C").members());
    next.put("compile", new JsonInteger(3));
    front.compile().channel().prepareBound(3, "C", new JsonObject(next));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void workerCannotReportACompileCheckpoint(boolean prepared) throws Exception {
    var front = initialized();
    var retainedA = checkpoint("A");
    front.compile().channel().bound(1, "A", retainedA);
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    var members = new java.util.LinkedHashMap<>(checkpoint("B").members());
    members.put("compile", new JsonInteger(2));

    var checkpoint = new JsonObject(members);
    worker.report(
        prepared ? Controls.prepareBound(2, "B", checkpoint) : Controls.bound(2, "B", checkpoint));
    assertEquals(stopped("1", "Worker stopped", "exited"), front.read());
    assertTrue(worker.destroyed());
    assertTrue(front.read().contains("ae/worker/stopped"));
    front.compile().exit();
    assertEquals(compileStopped("exited", LIMIT.toSeconds(), "{}"), front.read());
    front.send(request("2", "textDocument/hover", "{}"));
    String restored = seed(front, front.compile());
    var parsed =
        (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
    assertEquals(retainedA, ((JsonObject) parsed.value()).members().get("retained"));
    front.router.finish();
  }

  @Test
  void aStoppedCompileChildCannotPrepareAStaleCheckpoint() throws Exception {
    var front = initialized();
    var first = front.compile();
    var retainedA = checkpoint("A");
    first.channel().bound(1, "A", retainedA);
    first.report(Controls.prepareBound(2, "B", checkpoint("B")));
    first.awaitOutputHandled();
    assertTrue(first.destroyed());
    var members = new java.util.LinkedHashMap<>(checkpoint("B").members());
    members.put("compile", new JsonInteger(2));
    first.report(Controls.prepareBound(2, "B", new JsonObject(members)));
    first.awaitOutputHandled();

    front.send(request("2", "textDocument/hover", "{}"));
    String restored = seed(front, front.compile());
    var parsed =
        (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
    assertEquals(retainedA, ((JsonObject) parsed.value()).members().get("retained"));
  }

  @Test
  void invalidBoundCannotReplaceRetainedCheckpoint() throws Exception {
    var identity = new java.util.LinkedHashMap<>(checkpoint("different").members());
    var number = new java.util.LinkedHashMap<>(checkpoint("B").members());
    number.put("compile", new JsonInteger(9));
    var ready = new java.util.LinkedHashMap<>(checkpoint("B").members());
    ready.put(
        "design",
        new JsonObject(
            Map.of("tag", new JsonString("ready"), "recipe", new JsonString("corrupt"))));

    for (JsonObject invalid :
        List.of(new JsonObject(identity), new JsonObject(number), new JsonObject(ready))) {
      var front = initialized();
      var first = front.compile();
      JsonObject retainedA = checkpoint("A");
      first.channel().bound(1, "A", retainedA);
      front.send(request("1", "textDocument/hover", "{}"));
      front.take(first);

      first.channel().bound(2, "B", invalid);
      first.awaitOutputHandled();
      boolean rejected = first.destroyed();
      first.exit();

      front.send(request("2", "textDocument/hover", "{}"));
      var replacement = front.compile();
      String restored = seed(front, replacement);
      var parsed =
          (ReadResult.Accepted) CanonicalJson.read(restored.getBytes(StandardCharsets.UTF_8));
      var restoredSeed = (JsonObject) parsed.value();
      assertEquals(retainedA, restoredSeed.members().get("retained"), json(invalid));
      assertTrue(rejected, "the front must end the child that reported invalid state");
      assertTrue(front.waiting().contains(stopped("1", "Compile stopped", "exited")));
    }
  }

  @Test
  void theSeedHoldsTheLatestOfWhatTheEndedProcessReported() throws Exception {
    var front = initialized();
    var first = front.compile();
    var channel = first.channel();
    var context = new JsonObject(Map.of("generation", new JsonInteger(2)));
    var retained = checkpoint("snap");
    channel.accepted(buffer("b.ae", 2));
    channel.accepted(buffer("a.ae", 1));
    channel.accepted(buffer("c.ae", 1));
    channel.accepted(buffer("a.ae", 3));
    channel.closed("c.ae");
    channel.context(new JsonObject(Map.of("generation", new JsonInteger(1))));
    channel.context(context);
    channel.compiled(6);
    channel.compiled(7);
    channel.published("z.ae");
    channel.published("b.ae");
    channel.cleared("z.ae");
    channel.bound(3, "snap", retained);
    // Every open document waits for its text, then one has sent it.
    channel.resynchronizing();
    channel.accepted(buffer("b.ae", 4));
    first.awaitOutputHandled();

    front.send("x".repeat((int) BOUND + 1));

    assertEquals(
        "{\"awaiting\":[\"a.ae\"],\"blocked\":null,\"buffers\":["
            + json(buffer("a.ae", 3))
            + ","
            + json(buffer("b.ae", 4))
            + "],\"compile\":7,\"context\":"
            + json(context)
            + ",\"published\":[\"b.ae\"],\"retained\":"
            + json(retained)
            + "}",
        seed(front, front.compile()));
  }

  @Test
  void documentsThatNoLongerWaitLeaveNothingAwaitingInTheSeed() throws Exception {
    var front = initialized();
    var first = front.compile();
    var channel = first.channel();
    channel.accepted(buffer("a.ae", 1));
    channel.resynchronizing();
    channel.resynchronized();
    first.awaitOutputHandled();

    front.send("x".repeat((int) BOUND + 1));

    assertTrue(seed(front, front.compile()).startsWith("{\"awaiting\":[],"));
  }

  @Test
  void closingAWaitingDocumentRemovesItFromTheNextSeed() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 1));
    first.channel().accepted(buffer("b.ae", 1));
    first.channel().resynchronizing();
    first.channel().closed("a.ae");
    first.exit();
    first.awaitDestroyed();
    front.send(request("1", "textDocument/hover", "{}"));

    String restored = seed(front, front.compile());
    assertTrue(restored.startsWith("{\"awaiting\":[\"b.ae\"],"), restored);
    assertFalse(restored.contains(json(buffer("a.ae", 1))), restored);
    assertTrue(restored.contains(json(buffer("b.ae", 1))), restored);
  }

  @Test
  void anAcknowledgedResynchronizationKeepsOnlyTheRemainingWaitAcrossRestart() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 1));
    first.channel().accepted(buffer("b.ae", 1));
    front.send("not json");
    assertEquals("unreadable", front.take(first));
    first.channel().resynchronizationTakenWaiting();
    first.channel().accepted(buffer("a.ae", 2));
    first.exit();
    first.awaitDestroyed();

    front.send(request("1", "textDocument/hover", "{}"));
    var second = front.compile();
    String seed = seed(front, second);
    assertTrue(seed.startsWith("{\"awaiting\":[\"b.ae\"],"), seed);
    assertEquals("activate", front.take(second));
    assertEquals(request("1", "textDocument/hover", "{}"), front.take(second));
    assertEquals(1, front.waiting().stream().filter(s -> s.contains("Parse error")).count());
    assertEquals(1, front.waiting().stream().filter(s -> s.contains("ae/resync")).count());
  }

  @Test
  void anOversizedMalformedBodySeedsBuffersBeforeResynchronizingAndRetainsPartialWait()
      throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 1));
    first.channel().accepted(buffer("b.ae", 1));
    first.awaitOutputHandled();

    front.send("not json" + " ".repeat((int) BOUND));
    var second = front.compile();
    String initial = seed(front, second);
    assertTrue(initial.contains(json(buffer("a.ae", 1))), initial);
    assertTrue(initial.contains(json(buffer("b.ae", 1))), initial);
    assertEquals("unreadable", front.take(second));
    second.channel().resynchronizationTakenWaiting();
    assertEquals("unreadable", front.take(second));
    second.channel().resynchronizationTakenWaiting();
    second.channel().accepted(buffer("a.ae", 2));
    second.exit();
    second.awaitDestroyed();

    front.send(request("1", "textDocument/hover", "{}"));
    var third = front.compile();
    String restored = seed(front, third);
    assertTrue(restored.startsWith("{\"awaiting\":[\"b.ae\"],"), restored);
    assertEquals("activate", front.take(third));
    assertEquals(request("1", "textDocument/hover", "{}"), front.take(third));
    assertEquals(1, front.waiting().stream().filter(s -> s.contains("Parse error")).count());
    assertEquals(2, front.waiting().stream().filter(s -> s.contains("ae/resync")).count());
  }

  @Test
  void overflowCarriesUnacceptedChangesBeforeTheControlAcrossASecondStop() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 1));
    first.awaitOutputHandled();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    String change = notification("textDocument/didChange", "{\"n\":1}");
    String watched = notification("workspace/didChangeWatchedFiles", "{\"n\":2}");

    front.send(change);
    front.send(notification("custom/ignored", "{}"));
    front.send(watched);
    front.send("not json" + " ".repeat((int) BOUND));

    var second = front.compile();
    assertTrue(seed(front, second).contains(json(buffer("a.ae", 1))));
    assertEquals(change, front.take(second));
    second.exit();
    second.awaitDestroyed();
    front.send(request("2", "textDocument/hover", "{}"));

    var third = front.compile();
    assertTrue(seed(front, third).contains(json(buffer("a.ae", 1))));
    assertEquals(change, front.take(third));
    assertEquals(watched, front.take(third));
    assertEquals("unreadable", front.take(third));

    third.channel().resynchronizationTakenWaiting();
    assertEquals("unreadable", front.take(third));
    third.channel().resynchronizationTakenWaiting();
    assertEquals("activate", front.take(third));
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(third));
    assertEquals(
        List.of(
            "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            stopped("1", "Compile stopped", "overflow"),
            compileStopped("overflow", 5, "{\"a.ae\":1}"),
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            compileStopped("exited", 5, "{\"a.ae\":1}")),
        front.waiting());
  }

  @Test
  void anAcknowledgedControlDoesNotEraseTheNextOverflowedControl() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send("not json");
    assertEquals("unreadable", front.take(first));
    first.channel().resynchronizationTakenDone();
    first.awaitOutputHandled();

    front.send("not json" + " ".repeat((int) BOUND));
    var second = front.compile();
    seed(front, second);
    assertEquals("unreadable", front.take(second));
  }

  @Test
  void anOrdinaryReportDoesNotConsumeAResynchronizationAcrossTwoStops() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().resynchronized();
    first.awaitOutputHandled();
    front.send("not json" + " ".repeat((int) BOUND));

    var second = front.compile();
    seed(front, second);
    assertEquals("unreadable", front.take(second));
    second.channel().resynchronizationTakenDone();
    second.exit();
    second.awaitDestroyed();
    front.send(request("1", "textDocument/hover", "{}"));

    var third = front.compile();
    seed(front, third);
    assertEquals("unreadable", front.take(third));
  }

  @Test
  void anOrdinaryResynchronizationDoesNotAcknowledgeAnUnreadableBody() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send("not json");
    assertEquals("unreadable", front.take(first));
    first.channel().resynchronized();
    String change = notification("textDocument/didChange", "{}");
    front.send(change);
    first.exit();
    first.awaitDestroyed();
    front.send(request("1", "textDocument/hover", "{}"));

    var second = front.compile();
    seed(front, second);
    assertEquals("unreadable", front.take(second));
    assertEquals(change, front.take(second));
  }

  @Test
  void aLaterUnacknowledgedControlIsCarriedAfterAnEarlierAcknowledgement() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send("not json");
    assertEquals("unreadable", front.take(first));
    first.channel().resynchronizationTakenDone();

    front.send("also not json");
    assertEquals("unreadable", front.take(first));
    String change = notification("textDocument/didChange", "{}");
    front.send(change);
    first.exit();
    first.awaitDestroyed();
    front.send(request("1", "textDocument/hover", "{}"));

    var second = front.compile();
    seed(front, second);
    assertEquals("unreadable", front.take(second));
    second.channel().resynchronizationTakenDone();
    assertEquals(change, front.take(second));
    assertEquals("activate", front.take(second));
    assertEquals(request("1", "textDocument/hover", "{}"), front.take(second));
  }

  @Test
  void overflowResynchronizesAfterCarriedChangesAndKeepsTheBarrierAcrossRestart() throws Exception {
    var front = initialized();
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 1));
    first.awaitOutputHandled();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    String open = notification("textDocument/didOpen", "{\"path\":\"b.ae\"}");
    front.send(open);
    front.send(
        notification("textDocument/didChange", "{\"pad\":\"" + "x".repeat((int) BOUND) + "\"}"));

    var second = front.compile();
    seed(front, second);
    assertEquals(open, front.take(second));
    second.channel().accepted(buffer("b.ae", 1));
    assertEquals("unreadable", front.take(second));
    second.exit();
    second.awaitDestroyed();
    front.send(request("2", "textDocument/hover", "{}"));

    var third = front.compile();
    assertTrue(seed(front, third).contains(json(buffer("b.ae", 1))));
    assertEquals("unreadable", front.take(third));
    third.channel().resynchronizationTakenWaiting();
    third.channel().accepted(buffer("a.ae", 2));
    third.exit();
    third.awaitDestroyed();
    front.send(request("3", "textDocument/hover", "{}"));

    var fourth = front.compile();
    String restored = seed(front, fourth);
    assertTrue(restored.startsWith("{\"awaiting\":[\"b.ae\"],"), restored);
    assertEquals("activate", front.take(fourth));
    assertEquals(request("3", "textDocument/hover", "{}"), front.take(fourth));
    assertEquals(1, front.waiting().stream().filter(s -> s.contains("ae/resync")).count());
  }

  // The documents' wait for their text.

  @Test
  void aChangeThatEndsTheWaitLetsNoRequestByThatALaterBodyHolds() throws Exception {
    var front = initialized();
    var compile = front.compile();
    front.send("not json");
    assertEquals("unreadable", front.take(compile));
    compile.channel().resynchronizationTakenWaiting();
    var change = front.ask(compile);

    String didChange = notification("textDocument/didChange", "{}");
    front.send(didChange);
    front.send("not json");
    front.send(request("1", "ae/tool/list", ""));
    assertEquals(didChange, Front.within(change::get));
    // The change ended the first wait; the second body has not settled.
    compile.channel().resynchronized();
    assertEquals("unreadable", Front.within(front.takeLater(compile)::get));
    compile.channel().resynchronizationTakenWaiting();
    var _ = front.ask(compile);

    assertEquals(
        List.of(
            "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}"),
        front.waiting());
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
  }

  @Test
  void aBodyAStopHandsOnKeepsTheDocumentsWaitingUntilTheNextProcessHasActedOnIt() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    front.send("not json");
    first.exit();
    first.awaitDestroyed();
    front.send(request("2", "textDocument/hover", "{}"));
    var second = front.compile();
    front.take(second);
    // The process asks past its seed, which settles, and is handed the body, which has not.
    assertEquals("unreadable", front.take(second));

    front.send(request("3", "ae/tool/list", ""));
    second.channel().resynchronizing();
    assertEquals("activate", front.take(second));

    assertEquals(
        "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":3,\"jsonrpc\":\"2.0\"}",
        front.waiting().getLast());
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
  }

  @Test
  void anAcknowledgedBodyHandedOnRefusesRequestsUntilItSettles() throws Exception {
    var front = initialized();
    var first = front.compile();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    front.send("not json");
    first.exit();
    first.awaitDestroyed();
    String hover = request("2", "textDocument/hover", "{}");
    front.send(hover);
    var second = front.compile();
    front.take(second);
    assertEquals("unreadable", front.take(second));
    second.channel().resynchronizationTakenDone();
    second.awaitOutputHandled();

    front.send(request("3", "ae/tool/list", ""));
    assertTrue(front.waiting().contains(error("3", -32801, "Content modified")));
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
    assertEquals("activate", front.take(second));
    assertEquals(hover, front.take(second));
    front.send(request("4", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("4", "ae/tool/list", ""), front.take(front.worker()));
  }
}
