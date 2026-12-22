package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.move;
import static org.assemblyengine.serve.Front.notification;
import static org.assemblyengine.serve.Front.request;
import static org.assemblyengine.serve.Front.result;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The reader and the destinations of `ae serve`: what the reader answers itself, which queue each
/// message goes to, cancels, the bounds of the queues and what an overflow ends, the ends and
/// restarts of the compile process and the worker, and the client queue's coalescing and stall.
class RouterTest {
  private static final int JOB_IDENTIFIER_LENGTH = 64;
  private static final int WAIT_TIMEOUT_SECONDS = 30;
  private static final int INITIAL_COMPILE_GENERATION = 1;
  private static final int FIRST_TIMER_COUNT = 1;
  private static final int SECOND_TIMER_COUNT = 2;
  private static final int ONE_EXPECTED_MESSAGE = 1;
  private static final int FOUR_EXPECTED_MESSAGES = 4;
  private static final int SECOND_MESSAGE_INDEX = 1;
  private static final int NINTH_BUFFER_VERSION = 9;
  private static final int JOB_CHANNEL_ID = 9;
  private static final int SECOND_TOOL_CALL_ID = 2;
  private static final int FIRST_TOOL_CALL_ID = 1;
  private static final int JOB_RUNNING_ERROR_CODE = -32803;
  private static final long BOUND = 1000;

  private static String error(String id, int code, String message) {
    return "{\"error\":{\"code\":"
        + code
        + ",\"message\":\""
        + message
        + "\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  private static String error(String id, int code, String message, String data) {
    return "{\"error\":{\"code\":"
        + code
        + ",\"data\":"
        + data
        + ",\"message\":\""
        + message
        + "\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  // What the front sends after a compile overflow, asking for the text of every open document.
  private static final String RESYNC = "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}";

  private static String stopped(String id, String message, String reason) {
    return error(id, -32803, message, "{\"reason\":\"" + reason + "\"}");
  }

  private static String compileStopped(String reason, int seconds, String versions) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"ae/compile/stopped\",\"params\":{\"reason\":\""
        + reason
        + "\",\"seconds\":"
        + seconds
        + ",\"versions\":"
        + versions
        + "}}";
  }

  private static String workerStopped(String reason) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"ae/worker/stopped\",\"params\":{\"jobs\":[],"
        + "\"reason\":\""
        + reason
        + "\",\"sessions\":[]}}";
  }

  private static String padded(String id, String method, int size) {
    String start =
        "{\"jsonrpc\":\"2.0\",\"id\":"
            + id
            + ",\"method\":\""
            + method
            + "\",\"params\":{\"pad\":\"";
    return start + "x".repeat(size - start.length() - 3) + "\"}}";
  }

  // Initialization.

  @Test
  void initializeAnswersWithTheServeNamespacesBesideTheLanguageServersResult() throws Exception {
    var front = new Front(BOUND);

    front.send(request("1", "initialize", "{\"rootUri\":\"file:///site\"}"));

    assertEquals(
        List.of(
            "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"capabilities\":{\"experimental\":{\"ae\":"
                + "{\"protocol\":1,\"serve\":{\"namespaces\":[\"job\",\"scene\",\"tool\",\"workspace\"],"
                + "\"protocol\":1}}}}}}"),
        front.waiting());
    assertEquals("begin", front.take(front.compile()));
  }

  @Test
  void initializeRefusesEachServeOptionThatIsNoObjectOrNoLimitOfADay() throws Exception {
    var front = new Front(BOUND);
    List<String> refused =
        List.of(
            "\"fast\"",
            "null",
            "{\"compileLimit\":0}",
            "{\"compileLimit\":86401}",
            "{\"compileLimit\":\"60\"}",
            "{\"compileLimit\":null}");

    for (int index = 0; index < refused.size(); index++) {
      front.send(
          request(
              Integer.toString(index),
              "initialize",
              "{\"rootUri\":\"file:///site\",\"initializationOptions\":{\"ae\":{\"serve\":"
                  + refused.get(index)
                  + "}}}"));
    }
    front.send(
        request(
            "9",
            "initialize",
            "{\"rootUri\":\"file:///site\",\"initializationOptions\":{\"ae\":{\"serve\":{\"compileLimit\":86400}}}}"));

    List<String> answers = front.waiting();
    for (int index = 0; index < refused.size(); index++) {
      assertEquals(error(Integer.toString(index), -32602, "Invalid params"), answers.get(index));
    }
    assertTrue(answers.getLast().startsWith("{\"id\":9,\"jsonrpc\":\"2.0\",\"result\":"));
  }

  @Test
  void initializeRefusesWhatTheLanguageServerRefusesAndASecondInitialize() throws Exception {
    var front = new Front(BOUND);

    front.send(request("1", "initialize", "{}"));
    front.send(request("2", "initialize", "{\"rootUri\":\"file:///site\"}"));
    front.send(request("3", "initialize", "{\"rootUri\":\"file:///site\"}"));

    List<String> answers = front.waiting();
    assertEquals(error("1", -32602, "Invalid params"), answers.get(0));
    assertTrue(answers.get(1).startsWith("{\"id\":2,"));
    assertEquals(error("3", -32600, "Invalid Request"), answers.get(2));
  }

  @Test
  void theLimitTheClientGaveIsTheOneAStopNames() throws Exception {
    var front = new Front(BOUND);
    front.send(
        request(
            "1",
            "initialize",
            "{\"rootUri\":\"file:///site\",\"initializationOptions\":{\"ae\":{\"serve\":{\"compileLimit\":1}}}}"));
    front.read();

    front.send(padded("2", "textDocument/hover", (int) BOUND + 1));

    assertEquals(compileStopped("overflow", 1, "{}"), front.await(2).get(1));
  }

  @Test
  void aStopNamesTheDefaultLimitWhenTheClientGaveNone() throws Exception {
    var front = Front.initialized(BOUND);

    front.send(padded("2", "textDocument/hover", (int) BOUND + 1));

    assertEquals(compileStopped("overflow", 120, "{}"), front.await(2).get(1));
  }

  // What the reader answers itself.

  @Test
  void beforeInitializeTheReaderRefusesEveryRequestAndStartsNoWorker() throws Exception {
    var front = new Front(BOUND);

    front.send(request("1", "ae/elements", ""));
    front.send(request("2", "ae/tool/list", ""));
    front.send(request("4", "ae/job/start", "{}"));
    front.send(notification("textDocument/didOpen", "{}"));
    front.send(request("3", "initialize", "{\"rootUri\":\"file:///site\"}"));

    assertEquals(error("1", -32002, "Server not initialized"), front.waiting().get(0));
    assertEquals(error("2", -32002, "Server not initialized"), front.waiting().get(1));
    assertEquals(error("4", -32002, "Server not initialized"), front.waiting().get(2));
    assertEquals(List.of(), front.children.of(Launcher.Role.WORKER));
    // The notification before initialize had no effect: the session's first input is its start.
    assertEquals("begin", front.take(front.compile()));
  }

  @Test
  void anInvalidEnvelopeIsAnsweredWithANullId() throws Exception {
    var front = Front.initialized(BOUND);

    front.send("[1,2]");

    assertEquals(List.of(error("null", -32600, "Invalid Request")), front.waiting());
  }

  @Test
  void shutdownIsAnsweredAtOnceWhateverTheQueuesHoldAndEveryLaterRequestIsInvalid()
      throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.send(request("2", "ae/tool/list", ""));

    front.send(request("3", "shutdown", ""));
    front.send(request("4", "textDocument/hover", "{}"));
    front.send(request("5", "ae/job/list", ""));
    // After shutdown a notification has no effect, a cancel of a queued request among them.
    front.send(notification("$/cancelRequest", "{\"id\":1}"));

    assertEquals(
        List.of(
            "{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null}",
            error("4", -32600, "Invalid Request"),
            error("5", -32600, "Invalid Request")),
        front.waiting());
  }

  @Test
  void exitEndsWithStatusOneWithoutShutdownAndZeroAfterIt() throws Exception {
    var without = Front.initialized(BOUND);
    var after = Front.initialized(BOUND);

    without.send(notification("exit", ""));
    after.send(request("1", "shutdown", ""));
    after.send(notification("exit", ""));

    assertEquals(new Router.End(1, Router.Drain.WRITE), Front.within(without.router.end()::get));
    assertEquals(new Router.End(0, Router.Drain.WRITE), Front.within(after.router.end()::get));
  }

  @Test
  void theEndOfTheClientsInputEndsTheSessionAsExitDoes() throws Exception {
    var front = Front.initialized(BOUND);

    front.router.clientEnded();

    assertEquals(new Router.End(1, Router.Drain.WRITE), Front.within(front.router.end()::get));
  }

  @Test
  void whileTheDocumentsWaitForTheirTextARequestForTheWorkerIsRefused() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();

    // The request waits until the compile process has acted on the body before it.
    front.send("not json");
    front.send(request("1", "ae/tool/list", ""));
    assertEquals("unreadable", front.take(compile));
    compile.channel().resynchronizationTakenWaiting();
    var change = front.ask(compile);

    assertEquals(
        List.of(
            error("null", -32700, "Parse error"),
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            error("1", -32801, "Content modified")),
        front.waiting());
    front.send(notification("textDocument/didChange", "{}"));
    assertEquals(notification("textDocument/didChange", "{}"), Front.within(change::get));
    compile.channel().resynchronized();
    var next = front.ask(compile);
    front.send(request("2", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("2", "ae/tool/list", ""), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void anEarlierResynchronizationReportDoesNotClearALaterUnreadableBody() throws Exception {
    var front = Front.initialized(BOUND);
    front.send("not json one");
    assertEquals("unreadable", front.take(front.compile()));
    front.send("not json two");

    front.compile().channel().resynchronizationTakenDone();
    assertEquals("unreadable", front.take(front.compile()));
    front.send(request("0", "ae/tool/list", ""));
    assertEquals(error("0", -32801, "Content modified"), front.waiting().getLast());
    front.compile().channel().resynchronizationTakenDone();
    var next = front.ask(front.compile());
    front.send(request("1", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("1", "ae/tool/list", ""), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void anAcknowledgedUnreadableBodyStillRefusesRequestsUntilItSettles() throws Exception {
    var front = Front.initialized(BOUND);
    front.send("not json");
    assertEquals("unreadable", front.take(front.compile()));
    front.compile().channel().resynchronizationTakenDone();
    front.compile().awaitOutputHandled();

    front.send(request("0", "ae/tool/list", ""));
    assertEquals(error("0", -32801, "Content modified"), front.waiting().getLast());
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    var next = front.ask(front.compile());
    front.send(request("1", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("1", "ae/tool/list", ""), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void anAcknowledgedBodyDoesNotHoldRequestsAfterItsProcessExits() throws Exception {
    var front = Front.initialized(BOUND);
    var first = front.compile();
    front.send("not json");
    assertEquals("unreadable", front.take(first));
    first.channel().resynchronizationTakenDone();
    first.exit();
    assertEquals(compileStopped("exited", 120, "{}"), front.await(3).getLast());

    front.send(request("0", "ae/tool/list", ""));
    assertEquals("begin initialized", front.take(front.compile()));
    assertEquals("activate", front.take(front.compile()));
    var next = front.ask(front.compile());
    assertEquals(1, front.children.of(Launcher.Role.WORKER).size());
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("0", "ae/tool/list", ""), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void aBodyThatIsNotJsonBeforeInitializeLeavesNoDocumentWaiting() throws Exception {
    var front = new Front(BOUND);

    front.send("not json");
    front.send(request("1", "initialize", "{\"rootUri\":\"file:///site\"}"));
    assertEquals(3, front.waiting().size());
    assertEquals("unreadable", front.take(front.compile()));
    front.compile().channel().resynchronizationTakenDone();
    front.compile().awaitOutputHandled();
    front.send(request("2", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("2", "ae/tool/list", ""), front.take(front.worker()));
    assertEquals("begin", front.take(front.compile()));
  }

  // Routing and cancels.

  @Test
  void sceneRequestsUseTheCompileQueueAndAQueuedRequestCanBeCancelled() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/scene/designCells", "{}"));
    front.send(request("2", "ae/scene/tiles", "{}"));
    front.send(notification("$/cancelRequest", "{\"id\":1}"));

    assertEquals(List.of(error("1", -32800, "Request cancelled")), front.waiting());
    assertEquals(request("2", "ae/scene/tiles", "{}"), front.take(front.compile()));
  }

  @Test
  void sceneRequestsRemainOnTheCompileQueueDuringResynchronization() throws Exception {
    var front = Front.initialized(BOUND);
    front.send("not json");
    front.take(front.compile());
    front.compile().channel().resynchronizing();
    front.send(request("1", "ae/scene/designCells", "{}"));
    front.send(request("2", "ae/scene/tiles", "{}"));

    assertEquals(request("1", "ae/scene/designCells", "{}"), front.take(front.compile()));
    assertEquals(request("2", "ae/scene/tiles", "{}"), front.take(front.compile()));
  }

  @Test
  void eachMessageGoesToTheQueueItsMethodNames() throws Exception {
    var front = Front.initialized(BOUND);

    front.send(request("1", "ae/job/list", ""));
    front.send(request("2", "textDocument/hover", "{}"));
    front.send(request("3", "ae/tool/list", ""));

    assertEquals(request("2", "textDocument/hover", "{}"), front.take(front.compile()));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("1", "ae/job/list", ""), front.take(front.worker()));
    assertEquals(request("3", "ae/tool/list", ""), front.take(front.worker()));
  }

  @Test
  void aCancelOfAQueuedRequestRemovesItAndAnswersIt() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.send(request("2", "textDocument/hover", "{}"));

    front.send(notification("$/cancelRequest", "{\"id\":1}"));

    assertEquals(List.of(error("1", -32800, "Request cancelled")), front.waiting());
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(front.compile()));
  }

  @Test
  void aCancelOfATakenRequestGoesAheadOfWhatItsQueueHolds() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(front.compile());
    front.send(request("2", "textDocument/hover", "{}"));

    front.send(notification("$/cancelRequest", "{\"id\":1}"));

    assertEquals(notification("$/cancelRequest", "{\"id\":1}"), front.take(front.compile()));
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(front.compile()));
    assertEquals(List.of(), front.waiting());
  }

  @Test
  void aCancelOfAnyOtherIdHasNoEffect() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("2", "textDocument/hover", "{}"));

    front.send(notification("$/cancelRequest", "{\"id\":7}"));
    front.send(notification("$/cancelRequest", "{\"id\":[2]}"));

    assertEquals(List.of(), front.waiting());
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(front.compile()));
  }

  // Jobs and tool requests.

  @Test
  void fromTheMomentAStartIsQueuedAToolRequestIsRefusedAndAMoveDropped() throws Exception {
    var front = Front.initialized(BOUND);
    String start = request("1", "ae/job/start", "{}");
    front.send(request("0", "ae/tool/list", ""));

    front.send(start);
    front.send(request("2", "ae/tool/begin", "{}"));
    front.send(move("1", "corner", 0));
    front.send(request("3", "ae/job/list", ""));

    assertEquals(List.of(error("2", -32803, "Job running", "{\"start\":1}")), front.waiting());
    var worker = front.worker();
    front.take(worker);
    assertEquals(request("0", "ae/tool/list", ""), front.take(worker));
    assertEquals(start, front.take(worker));
    assertEquals(request("3", "ae/job/list", ""), front.take(worker));
  }

  @Test
  void aStartAnsweredWithAnErrorHoldsNoToolRequestBack() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/job/start", "{}"));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    front.reply(
        worker,
        "{\"error\":{\"code\":-32602,\"message\":\"Invalid"
            + " params\"},\"id\":1,\"jsonrpc\":\"2.0\"}");
    front.await(1);
    front.send(request("2", "ae/tool/begin", "{}"));

    assertEquals(request("2", "ae/tool/begin", "{}"), front.take(worker));
  }

  @Test
  void aCancelledQueuedStartHoldsNoToolRequestBack() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("0", "ae/tool/list", ""));
    front.send(request("1", "ae/job/start", "{}"));

    front.send(notification("$/cancelRequest", "{\"id\":1}"));
    front.send(request("2", "ae/tool/begin", "{}"));

    assertEquals(List.of(error("1", -32800, "Request cancelled")), front.waiting());
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    assertEquals(request("2", "ae/tool/begin", "{}"), front.take(worker));
  }

  @Test
  void aWorkerHearsTheRetainedSnapshotBeforeTheFirstMessageAfterItChanges() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    assertEquals("retained none", front.take(worker));
    assertEquals(request("1", "ae/tool/list", ""), front.take(worker));

    compile.channel().bound(1, "abc", RouterRestartTest.checkpoint("abc"));
    compile.awaitOutputHandled();
    front.send(request("2", "ae/tool/list", ""));
    front.send(request("3", "ae/tool/list", ""));

    assertEquals("retained abc", front.take(worker));
    assertEquals(request("2", "ae/tool/list", ""), front.take(worker));
    assertEquals(request("3", "ae/tool/list", ""), front.take(worker));
  }

  // Bounds and stops.

  @Test
  void aCompileQueueAtTheBoundHoldsAndOneByteMoreOverflowsIt() throws Exception {
    var front = Front.initialized(BOUND);
    String exact = padded("1", "textDocument/hover", (int) BOUND);

    front.send(exact);
    assertEquals(List.of(), front.waiting());
    front.send(padded("2", "textDocument/hover", 80));

    assertEquals(
        List.of(
            stopped("1", "Compile stopped", "overflow"),
            stopped("2", "Compile stopped", "overflow"),
            compileStopped("overflow", 120, "{}"),
            RESYNC),
        front.waiting());
  }

  @Test
  void anOverflowAnswersWhatTheProcessTookAndHeldAndStartsANewOneThatBeginsFirst()
      throws Exception {
    var front = Front.initialized(BOUND);
    var first = front.compile();
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(first);
    first.channel().compileStarted(1, java.util.Map.of("a.ae", 3));
    front.send(notification("textDocument/didChange", "{}"));
    front.send(request("2", "textDocument/hover", "{}"));
    first.awaitOutputHandled();

    front.send(padded("3", "textDocument/hover", (int) BOUND));

    assertEquals(
        List.of(
            stopped("1", "Compile stopped", "overflow"),
            stopped("2", "Compile stopped", "overflow"),
            stopped("3", "Compile stopped", "overflow"),
            compileStopped("overflow", 120, "{\"a.ae\":3}"),
            RESYNC),
        front.waiting());
    assertTrue(first.destroyed());
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals("begin initialized", front.take(front.compile()));
    assertEquals(notification("textDocument/didChange", "{}"), front.take(front.compile()));
  }

  @Test
  void aCancelPutAtTheFrontOfAFullQueueOverflowsIt() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(front.compile());
    front.send(padded("2", "textDocument/hover", (int) BOUND - 10));

    front.send(notification("$/cancelRequest", "{\"id\":1}"));

    assertEquals(
        List.of(
            stopped("1", "Compile stopped", "overflow"),
            stopped("2", "Compile stopped", "overflow"),
            compileStopped("overflow", 120, "{}"),
            RESYNC),
        front.waiting());
  }

  @Test
  void aNewerMoveTakesThePlaceOfTheUnsentOneBeforeTheBoundIsCounted() throws Exception {
    var front = Front.initialized(BOUND);
    String first = move("1", "corner", 0);
    int size = first.length();
    front.send(request("0", "ae/tool/list", ""));
    front.take(front.worker());
    front.take(front.worker());
    front.send(padded("9", "ae/job/list", (int) BOUND - size));
    front.send(first);

    front.send(move("1", "corner", 0));

    assertEquals(List.of(), front.waiting());
    front.send(move("1", "corner", 1));
    assertEquals(
        List.of(
            stopped("0", "Worker stopped", "overflow"),
            stopped("9", "Worker stopped", "overflow"),
            workerStopped("overflow")),
        front.await(3));
  }

  @Test
  void aWorkerOverflowAnswersItsRequestsAndTheNextMessageStartsANewWorker() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/list", ""));
    var first = front.worker();
    front.take(first);
    front.take(first);
    front.send(request("2", "ae/job/list", ""));

    front.send(padded("3", "ae/job/list", (int) BOUND));

    assertEquals(
        List.of(
            stopped("1", "Worker stopped", "overflow"),
            stopped("2", "Worker stopped", "overflow"),
            stopped("3", "Worker stopped", "overflow"),
            workerStopped("overflow")),
        front.await(4));
    assertTrue(first.destroyed());
    front.send(move("1", "corner", 0));
    assertEquals(2, front.children.of(Launcher.Role.WORKER).size());
  }

  @Test
  void aCompileProcessThatExitsIsStartedAgainByTheNextRequestAndNotByANotification()
      throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(front.compile());
    front.send(request("2", "textDocument/hover", "{}"));

    front.compile().exit();
    front.await(3);
    front.send(notification("textDocument/didSave", "{}"));
    assertEquals(1, front.children.of(Launcher.Role.COMPILE).size());
    front.send(request("3", "textDocument/hover", "{}"));

    assertEquals(
        List.of(
            stopped("1", "Compile stopped", "exited"),
            stopped("2", "Compile stopped", "exited"),
            compileStopped("exited", 120, "{}")),
        front.waiting());
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals("begin initialized", front.take(front.compile()));
    assertEquals("activate", front.take(front.compile()));
    assertEquals(notification("textDocument/didSave", "{}"), front.take(front.compile()));
    assertEquals(request("3", "textDocument/hover", "{}"), front.take(front.compile()));
  }

  @Test
  void whatAnEndedProcessWroteBeforeItEndedIsDropped() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/list", ""));
    var first = front.worker();
    front.take(first);
    front.take(first);
    front.send(padded("2", "ae/job/list", (int) BOUND + 1));
    front.await(3);

    front.reply(first, result("1", "{\"tools\":[]}"));
    first.channel().bound(1, "abc", RouterRestartTest.checkpoint("abc"));
    first.awaitOutputHandled();

    assertEquals(3, front.waiting().size());
    front.send(request("4", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
  }

  @Test
  void aWorkerHeldInAToolCallFor30SecondsIsEndedAndAnAnsweredOneIsNot() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    worker.channel().toolCalling(new JsonInteger(FIRST_TOOL_CALL_ID));
    front.awaitTimers(Duration.ofSeconds(WAIT_TIMEOUT_SECONDS), FIRST_TIMER_COUNT);
    front.reply(worker, result("1", "{\"tools\":[]}"));
    front.await(1);
    front.fire(Duration.ofSeconds(30));
    assertFalse(worker.destroyed());

    front.send(request("2", "ae/tool/begin", "{}"));
    front.take(worker);
    worker.channel().toolCalling(new JsonInteger(SECOND_TOOL_CALL_ID));
    front.awaitTimers(Duration.ofSeconds(WAIT_TIMEOUT_SECONDS), FIRST_TIMER_COUNT);
    front.fire(Duration.ofSeconds(30));

    assertEquals(
        List.of(stopped("2", "Worker stopped", "unresponsive"), workerStopped("unresponsive")),
        front.await(3).subList(1, 3));
    assertTrue(worker.destroyed());
  }

  @Test
  void aStoppedWorkerReportsItsOpenToolSessionButNotOneItCancelled() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/begin", "{}"));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    worker.channel().toolOpened("1");
    front.reply(worker, result("1", "{\"session\":\"1\",\"handles\":[],\"overlay\":[]}"));
    front.await(1);
    worker.exit();
    front.await(2);
    assertEquals(
        "{\"jsonrpc\":\"2.0\",\"method\":\"ae/worker/stopped\",\"params\":{\"jobs\":[],\"reason\":\"exited\",\"sessions\":[\"1\"]}}",
        front.waiting().get(1));

    var another = Front.initialized(BOUND);
    another.send(request("2", "ae/tool/begin", "{}"));
    var next = another.worker();
    another.take(next);
    another.take(next);
    next.channel().toolOpened("1");
    another.reply(next, result("2", "{\"session\":\"1\",\"handles\":[],\"overlay\":[]}"));
    another.await(1);
    another.send(request("3", "ae/tool/cancel", "{\"session\":\"1\"}"));
    another.take(next);
    next.channel().toolClosed();
    another.reply(next, result("3", "null"));
    another.await(2);
    next.exit();
    another.await(3);
    assertEquals(workerStopped("exited"), another.waiting().get(2));
  }

  @Test
  void toolFailureAnswersRequestsAndWaitsForExitBeforeNotifyingOrReplacing() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/begin", "{}"));
    var worker = front.worker();
    front.delivery(worker);
    front.take(worker);
    front.send(request("2", "ae/tool/list", ""));
    worker.delayExit();
    try {
      worker.channel().toolFailed();
      assertEquals(stopped("1", "Worker stopped", "tool_failure"), front.read());
      assertEquals(stopped("2", "Worker stopped", "tool_failure"), front.read());
      Front.within(() -> {
        front.send(request("3", "ae/tool/list", ""));
        front.send("[]");
        return null;
      });
      assertTrue(front.read().contains("Invalid Request"));
      assertTrue(front.waiting().isEmpty());
      assertEquals(List.of(worker), front.children.of(Launcher.Role.WORKER));
      assertTrue(worker.destroyed());
    } finally {
      worker.releaseExit();
    }
    assertEquals(workerStopped("tool_failure"), front.read());
    var replacement = front.children.awaitReplacement(worker);
    front.delivery(replacement);
    assertEquals(request("3", "ae/tool/list", ""), front.take(replacement));
    front.router.finish();
  }

  @Test
  void oversizedBeginKeepsItsLoadAndCountUntilTheSessionEnds() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    compile.channel().bound(INITIAL_COMPILE_GENERATION, "A", loadedCheckpoint("A", "a"));
    compile.awaitOutputHandled();
    front.send(request("1", "ae/tool/begin", "{}"));
    var worker = front.worker();
    var first = (Delivery.Retained) front.delivery(worker);
    assertEquals(0, first.load().orElseThrow().sessions());
    front.take(worker);

    compile.channel().bound(2, "B", loadedCheckpoint("B", "b"));
    compile.awaitOutputHandled();
    worker.channel().toolOpened("1");
    front.reply(
        worker,
        result("1", "{\"session\":\"1\",\"handles\":[\"" + "x".repeat((int) BOUND) + "\"]}"));
    assertEquals(
        error("1", -32803, "Response too large", "{\"limit\":" + BOUND + "}"),
        front.await(1).getFirst());

    front.send(request("2", "ae/tool/begin", "{}"));
    var next = (Delivery.Retained) front.delivery(worker);
    assertEquals(1, next.load().orElseThrow().sessions());
    front.take(worker);
    front.reply(worker, error("2", -32803, "Session open", "{\"session\":\"1\"}"));
    front.await(2);
    assertFalse(worker.destroyed());

    front.send(request("3", "ae/tool/cancel", "{\"session\":\"1\"}"));
    front.take(worker);
    worker.channel().toolClosed();
    front.reply(worker, result("3", "null"));
    front.await(3);
    worker.delayExit();
    try {
      front.send(request("4", "ae/tool/begin", "{}"));
      var retiring = front.takeLater(worker);
      assertEquals("end", retiring.get(5, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(worker.destroyed());
      assertEquals(List.of(worker), front.children.of(Launcher.Role.WORKER));
      Front.within(() -> {
        front.send(request("5", "ae/tool/list", ""));
        return null;
      });
      assertEquals(List.of(worker), front.children.of(Launcher.Role.WORKER));
      assertEquals(3, front.waiting().size());
    } finally {
      worker.releaseExit();
    }
    var replacement = front.children.awaitReplacement(worker);
    var heard = (Delivery.Retained) front.delivery(replacement);
    assertEquals(1, heard.load().orElseThrow().sessions());
    assertEquals(
        Map.of("fixture.used", "sha256:" + "b".repeat(JOB_IDENTIFIER_LENGTH)),
        heard.load().orElseThrow().fingerprints());
    assertEquals(request("4", "ae/tool/begin", "{}"), front.take(replacement));
    assertEquals(request("5", "ae/tool/list", ""), front.take(replacement));
    assertEquals(3, front.waiting().size());
    front.router.finish();
  }

  private static JsonObject loadedCheckpoint(String id, String digit) {
    String digest = digit.repeat(64);
    byte[] lock =
        ("{\"components\":{\"fixture.used\":\"sha256:" + digest + "\"},\"libraries\":{}}")
            .getBytes(StandardCharsets.UTF_8);
    var load =
        new EditorResult.RegisteredLoad(
            Map.of("fixture.used", "sha256:" + digest), List.of("fixture.used"), Optional.of(lock));
    var inputs =
        List.of(
            new EditorResult.Input("jar", ".ae/components/" + digest + ".jar", Optional.of(digest)),
            new EditorResult.Input("lock", "ae.lock", Optional.of(Fingerprint.of(lock).digits())));
    return CheckpointCodec.write(
        new BoundSnapshot(
            id,
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(id.equals("A") ? 1 : 2),
            Optional.of(new EditorResult.Metadata(List.of(), Map.of(), List.of())),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.of(load)));
  }

  @Test
  void commitWaitsForEarlierBufferChangeAndReceivesItsText() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    compile.channel().bound(1, "A", loadedCheckpoint("A", "a"));
    compile.awaitOutputHandled();
    String change = notification("textDocument/didChange", "{}");
    front.send(change);
    front.send(request("1", "ae/tool/commit", "{\"session\":\"1\"}"));
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());

    assertEquals(change, front.take(compile));
    compile.channel().accepted(buffer("a.ae", NINTH_BUFFER_VERSION));
    var next = front.ask(compile);
    var worker = front.worker();
    var heard = (Delivery.Retained) front.delivery(worker);
    assertEquals(List.of(buffer("a.ae", 9)), heard.load().orElseThrow().current().buffers());
    assertEquals(request("1", "ae/tool/commit", "{\"session\":\"1\"}"), front.take(worker));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void syntaxPublicationsReachTheWorkerAndLaterPublicationsClearThem() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    compile.channel().bound(INITIAL_COMPILE_GENERATION, "A", loadedCheckpoint("A", "a"));
    compile.channel().syntaxPublished("a.ae");
    compile.awaitOutputHandled();
    front.send(request("1", "ae/job/result", "{\"job\":\"x\"}"));
    var worker = front.worker();
    var heard = (Delivery.Retained) front.delivery(worker);
    assertEquals(List.of("a.ae"), heard.load().orElseThrow().current().syntax());
    front.take(worker);
    compile.channel().published("a.ae");
    compile.awaitOutputHandled();
    front.send(request("2", "ae/job/result", "{\"job\":\"x\"}"));
    heard = (Delivery.Retained) front.delivery(worker);
    assertEquals(List.of(), heard.load().orElseThrow().current().syntax());
    front.take(worker);
  }

  @Test
  void jobResultAndCancelWaitInOrderForEarlierBufferChange(@TempDir Path site) throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(BOUND, ledger);
      var compile = front.compile();
      compile.channel().bound(INITIAL_COMPILE_GENERATION, "A", loadedCheckpoint("A", "a"));
      compile.awaitOutputHandled();
      String job = "a".repeat(JOB_IDENTIFIER_LENGTH);
      front.send(request("9", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(JOB_CHANNEL_ID), job);
        return null;
      });
      front.reply(worker, result("9", "{\"job\":\"" + job + "\"}"));
      front.await(ONE_EXPECTED_MESSAGE);
      String change = notification("textDocument/didChange", "{}");
      String result = request("1", "ae/job/result", "{\"job\":\"" + job + "\"}");
      String cancel = request("2", "ae/job/cancel", "{\"job\":\"" + job + "\"}");
      front.send(change);
      front.send(result);
      front.send(cancel);
      assertEquals(change, front.take(compile));
      compile.channel().accepted(buffer("a.ae", NINTH_BUFFER_VERSION));
      var next = front.ask(compile);
      var heard = (Delivery.Retained) front.delivery(worker);
      assertEquals(
          List.of(buffer("a.ae", NINTH_BUFFER_VERSION)),
          heard.load().orElseThrow().current().buffers());
      assertEquals(result, front.take(worker));
      assertEquals(cancel, front.take(worker));
      assertStillWaitingForCompileInput(front, next);
      front.router.finish();
    }
  }

  @Test
  void aWorkerThatHoldsAJobCancelFor10SecondsIsEnded() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/job/cancel", "{\"job\":\"x\"}"));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    front.fire(Duration.ofSeconds(30));
    assertFalse(worker.destroyed());
    front.fire(Duration.ofSeconds(10));

    assertEquals(
        List.of(stopped("1", "Worker stopped", "cancel_timeout"), workerStopped("cancel_timeout")),
        front.await(2));
  }

  @Test
  void unknownJobCancelDoesNotPassAHeldResult() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    compile.channel().bound(INITIAL_COMPILE_GENERATION, "A", loadedCheckpoint("A", "a"));
    compile.awaitOutputHandled();
    String change = notification("textDocument/didChange", "{}");
    String result = request("1", "ae/job/result", "{\"job\":\"x\"}");
    String cancel = request("2", "ae/job/cancel", "{\"job\":\"x\"}");
    front.send(change);
    front.send(result);
    front.send(cancel);
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    assertEquals(change, front.take(compile));
    compile.channel().accepted(buffer("a.ae", NINTH_BUFFER_VERSION));
    var next = front.ask(compile);
    var worker = front.worker();
    front.delivery(worker);
    assertEquals(result, front.take(worker));
    assertEquals(cancel, front.take(worker));
    assertStillWaitingForCompileInput(front, next);
  }

  private static void assertStillWaitingForCompileInput(Front front, CompletableFuture<String> next)
      throws Exception {
    assertFalse(next.isDone());
    // The same feeder writes every delivery in order. The outstanding take must receive our
    // next request, even if an unexpected earlier delivery would still be in transit.
    String hover = request("7", "textDocument/hover", "{}");
    front.send(hover);
    assertEquals(hover, Front.within(next::get));
  }

  @Test
  void cancelBehindHeldResultStillCountsTheCombinedQueue(@TempDir Path site) throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(BOUND, ledger);
      var compile = front.compile();
      compile.channel().bound(INITIAL_COMPILE_GENERATION, "A", loadedCheckpoint("A", "a"));
      compile.awaitOutputHandled();
      String job = "a".repeat(JOB_IDENTIFIER_LENGTH);
      front.send(request("9", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(JOB_CHANNEL_ID), job);
        return null;
      });
      front.reply(worker, result("9", "{\"job\":\"" + job + "\"}"));
      front.await(ONE_EXPECTED_MESSAGE);
      front.send(notification("textDocument/didChange", "{}"));
      String cancel = request("2", "ae/job/cancel", "{\"job\":\"" + job + "\"}");
      String base = request("1", "ae/job/result", "{\"job\":\"" + job + "\",\"padding\":\"\"}");
      int padding = (int) BOUND - base.length() - cancel.length() + 1;
      String result =
          request(
              "1",
              "ae/job/result",
              "{\"job\":\"" + job + "\",\"padding\":\"" + "x".repeat(padding) + "\"}");
      front.send(result);
      front.send(cancel);
      front.await(FOUR_EXPECTED_MESSAGES);
      assertTrue(
          front.waiting().stream()
              .anyMatch(value ->
                  value.contains("\"method\":\"ae/worker/stopped\"")
                      && value.contains("\"reason\":\"overflow\"")
                      && value.contains(job)));
      front.router.finish();
    }
  }

  @Test
  void aResponseLargerThanTheBoundIsAnsweredWithTheLimitInstead() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(front.compile());

    front.reply(front.compile(), result("1", "\"" + "x".repeat((int) BOUND) + "\""));

    assertEquals(
        List.of(error("1", -32803, "Response too large", "{\"limit\":" + BOUND + "}")),
        front.await(1));
  }

  // The client queue.

  @Test
  void aNewerNotificationOfAKeyTakesThePlaceOfTheUnsentOneAndGoesToTheEnd() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    String a1 =
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"diagnostics\":[1],\"uri\":\"a\"}}";
    String b =
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"diagnostics\":[],\"uri\":\"b\"}}";
    String a2 =
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"diagnostics\":[],\"uri\":\"a\"}}";
    String status = "{\"jsonrpc\":\"2.0\",\"method\":\"ae/status\",\"params\":{\"compile\":1}}";
    String other = "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}";

    String last = result("9", "null");
    for (String message : List.of(a1, status, other, b, other, a2, status, last)) {
      front.reply(compile, message);
    }

    assertEquals(List.of(other, b, other, a2, status, last), front.awaitLast(last));
  }

  @Test
  void aPreviewIsReplacedOnlyByOneOfItsSessionAndProgressOnlyByOneOfItsJob() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("0", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    String one = notification("ae/tool/preview", "{\"session\":\"1\",\"n\":1}");
    String two = notification("ae/tool/preview", "{\"session\":\"2\",\"n\":1}");
    String oneAgain = notification("ae/tool/preview", "{\"session\":\"1\",\"n\":2}");
    String first = notification("ae/job/progress", "{\"job\":\"a\",\"done\":1}");
    String second = notification("ae/job/progress", "{\"job\":\"b\",\"done\":1}");
    String firstAgain = notification("ae/job/progress", "{\"job\":\"a\",\"done\":2}");
    String last = result("9", "null");

    for (String message : List.of(one, two, oneAgain, first, second, firstAgain, last)) {
      front.reply(worker, message);
    }

    List<String> canonical =
        List.of(two, oneAgain, second, firstAgain).stream().map(RouterTest::canonical).toList();
    assertEquals(canonical, front.awaitLast(last).subList(0, 4));
  }

  private static String canonical(String message) {
    var read =
        (ReadResult.Accepted) CanonicalJson.readValue(message.getBytes(StandardCharsets.UTF_8));
    return new String(CanonicalJson.write(read.value()), StandardCharsets.UTF_8);
  }

  @Test
  void aClientThatHasReadNothingIsEndedOncePastTheBoundAndAReadingOneIsNot() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    String large =
        "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\",\"params\":\"" + "x".repeat(600) + "\"}";
    front.reply(compile, large);
    front.reply(compile, large);
    front.await(2);

    front.router.writing(front.client.progress());
    front.client.wrote(10);
    front.fire(Duration.ofSeconds(30));
    assertFalse(front.router.end().isDone());
    front.router.writing(front.client.progress());
    front.fire(Duration.ofSeconds(30));

    assertEquals(new Router.End(1, Router.Drain.DROP), Front.within(front.router.end()::get));
    assertTrue(front.errors.toString(StandardCharsets.UTF_8).contains(Long.toString(BOUND)));
  }

  @Test
  void aStalledClientIsEndedWhenAMessagePutsItPastTheBoundAndOneThatReadsAgainIsNot()
      throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    String part =
        "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\",\"params\":\"" + "x".repeat(400) + "\"}";
    front.reply(compile, part);
    front.await(1);
    front.router.writing(front.client.progress());
    front.fire(Duration.ofSeconds(30));
    assertTrue(front.client.stalled());

    front.client.wrote(10);
    front.reply(compile, part);
    front.reply(compile, part);
    front.await(3);
    assertFalse(front.router.end().isDone());
    // Two messages fit. Hold them through a stall, then cross the bound with the next message.
    assertEquals(part, front.read());
    front.router.writing(front.client.progress());
    front.fire(Duration.ofSeconds(30));
    assertTrue(front.client.stalled());
    assertFalse(front.router.end().isDone());
    front.reply(compile, part);

    assertEquals(new Router.End(1, Router.Drain.DROP), Front.within(front.router.end()::get));
  }

  @Test
  void aClientWithNothingToReadHasNotStalled() throws Exception {
    var front = Front.initialized(BOUND);
    long progress = front.client.progress();

    front.router.writing(progress);
    front.fire(Duration.ofSeconds(30));

    assertFalse(front.client.stalled());
  }

  @Test
  void aStalledClientExactlyAtTheBoundGoesOnAndOneByteMoreEndsIt() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    String prefix = "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\",\"params\":\"";
    String exact = prefix + "x".repeat((int) BOUND - prefix.length() - 2) + "\"}";
    front.reply(compile, exact);
    front.await(1);

    front.router.writing(front.client.progress());
    front.fire(Duration.ofSeconds(30));
    assertFalse(front.router.end().isDone());
    front.reply(compile, "{\"jsonrpc\":\"2.0\",\"method\":\"m\"}");

    assertEquals(new Router.End(1, Router.Drain.DROP), Front.within(front.router.end()::get));
  }

  @Test
  void aToolRequestWhileTwoStartsWaitNamesTheFirst() throws Exception {
    var front = Front.initialized(BOUND);

    front.send(request("\"b\"", "ae/job/start", "{}"));
    front.send(request("\"a\"", "ae/job/start", "{}"));
    front.send(request("2", "ae/tool/list", ""));

    assertEquals(List.of(error("2", -32803, "Job running", "{\"start\":\"b\"}")), front.waiting());
  }

  @Test
  void aWorkerThatEndsAnswersTheStartItHeldAndHoldsNoToolRequestBack() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/job/start", "{}"));
    front.take(front.worker());
    front.take(front.worker());

    front.worker().exit();
    front.await(2);
    front.send(request("2", "ae/tool/list", ""));

    assertEquals(
        List.of(stopped("1", "Worker stopped", "exited"), workerStopped("exited")),
        front.waiting());
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("2", "ae/tool/list", ""), front.take(front.worker()));
  }

  @Test
  void aMoveIsKeptAcrossARequestOfItsSessionAndReplacedPastAnotherSessions() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("0", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    String remove =
        request("1", "ae/tool/remove", "{\"session\":\"1\",\"handle\":\"corner\",\"index\":0}");
    String other = request("2", "ae/tool/commit", "{\"session\":\"2\"}");

    front.send(move("1", "corner", 0));
    front.send(remove);
    front.send(move("1", "corner", 0).replace("[0,0,0]", "[1,0,0]"));
    front.send(other);
    front.send(move("1", "corner", 0).replace("[0,0,0]", "[2,0,0]"));

    assertEquals(move("1", "corner", 0), front.take(worker));
    assertEquals(remove, front.take(worker));
    assertEquals(other, front.take(worker));
    assertEquals(move("1", "corner", 0).replace("[0,0,0]", "[2,0,0]"), front.take(worker));
  }

  @Test
  void whatAChildSendsAfterExitIsNotWritten() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();

    front.send(notification("exit", ""));
    front.reply(compile, "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}");
    compile.awaitOutputHandled();

    assertEquals(List.of(), front.waiting());
  }

  @Test
  void aResponseTooLargeAnswersItsRequestSoAStopDoesNotAnswerItAgain() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(front.compile());
    front.reply(front.compile(), result("1", "\"" + "x".repeat((int) BOUND) + "\""));
    front.await(1);

    front.compile().exit();

    assertEquals(
        List.of(
            error("1", -32803, "Response too large", "{\"limit\":" + BOUND + "}"),
            compileStopped("exited", 120, "{}")),
        front.await(2));
  }

  /// A buffer as a compile process reports one it accepted.
  static JsonObject buffer(String path, int version) {
    return new JsonObject(
        Map.of(
            "path", new JsonString(path),
            "text", new JsonString("text of " + version),
            "version", new JsonInteger(version)));
  }

  @Test
  void aStopNamesTheVersionsOfTheLatestCompileRunningOrElseOfTheBuffersAccepted() throws Exception {
    var running = Front.initialized(BOUND);
    var ran = Front.initialized(BOUND);
    running.compile().channel().compileStarted(1, Map.of("a.ae", 1));
    running.compile().channel().compileStarted(2, Map.of("a.ae", 2));
    running.compile().channel().accepted(buffer("a.ae", 3));
    ran.compile().channel().compileStarted(1, Map.of("a.ae", 5));
    ran.compile().channel().compileEnded(1);
    // The buffers the overflow or the end kept from compiling, in path order.
    ran.compile().channel().accepted(buffer("b.ae", 2));
    ran.compile().channel().accepted(buffer("a.ae", 6));

    // Each pump handles the reports already in its pipe before it tells the router about EOF.
    running.compile().exit();
    ran.compile().exit();

    assertEquals(List.of(compileStopped("exited", 120, "{\"a.ae\":2}")), running.await(1));
    assertEquals(List.of(compileStopped("exited", 120, "{\"a.ae\":6,\"b.ae\":2}")), ran.await(1));
  }

  @Test
  void aStopNamesAnOpenKitAmongTheBuffersAccepted() throws Exception {
    var front = Front.initialized(BOUND);
    var first = front.compile();
    first.channel().accepted(buffer("a.ae", 6));
    first.channel().accepted(buffer("data/kits/wall.aekit", 4));

    first.exit();
    String versions = "{\"a.ae\":6,\"data/kits/wall.aekit\":4}";
    assertEquals(List.of(compileStopped("exited", 120, versions)), front.await(1));

    // A successor that cannot read its start is named the versions captured for that start.
    front.send(request("1", "textDocument/hover", "{}"));
    var second = front.compile();
    var seed = ((Delivery.Begin) front.delivery(second)).seed();
    second.report(Controls.inputResourceFailed());
    second.awaitOutputHandled();

    // The successor takes the kit's text, which its compile reads.
    var seeded = new String(CanonicalJson.write(seed), StandardCharsets.UTF_8);
    assertTrue(seeded.contains("data/kits/wall.aekit"), seeded);
    assertTrue(
        front.waiting().contains(compileStopped("resource", 120, versions)),
        front.waiting()::toString);
  }

  @Test
  void aStopNamesACompileStillRunningAheadOfALaterOneThatEnded() throws Exception {
    var front = Front.initialized(BOUND);
    // Run 1 is superseded and still in a lowerer; run 2 started after it and has ended.
    front.compile().channel().compileStarted(1, Map.of("a.ae", 1));
    front.compile().channel().compileStarted(2, Map.of("a.ae", 2));
    front.compile().channel().compileEnded(2);

    // Closing the writer preserves the reports ahead of EOF on the same pipe.
    front.compile().exit();

    assertEquals(List.of(compileStopped("exited", 120, "{\"a.ae\":1}")), front.await(1));
  }

  @Test
  void aStopNamesNoCompileOfAProcessEndedBeforeIt() throws Exception {
    var front = Front.initialized(BOUND);
    var first = front.compile();
    first.channel().compileStarted(3, Map.of("a.ae", 1));
    first.awaitOutputHandled();

    front.send(padded("1", "textDocument/hover", (int) BOUND + 1));
    assertEquals(compileStopped("overflow", 120, "{\"a.ae\":1}"), front.waiting().get(1));
    var second = front.compile();
    second.channel().compileStarted(1, Map.of("a.ae", 2));
    second.channel().compileEnded(1);

    second.exit();

    // No compile runs and no buffer was accepted, so the stop names no version.
    assertEquals(compileStopped("exited", 120, "{}"), front.await(4).get(3));
  }

  @Test
  void aWorkerHeldInAnyToolRequestFor30SecondsIsEnded() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/insert", "{}"));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    worker.channel().toolCalling(new JsonInteger(FIRST_TOOL_CALL_ID));
    front.awaitTimers(Duration.ofSeconds(WAIT_TIMEOUT_SECONDS), FIRST_TIMER_COUNT);
    front.fire(Duration.ofSeconds(30));

    assertEquals(
        List.of(stopped("1", "Worker stopped", "unresponsive"), workerStopped("unresponsive")),
        front.await(2));
  }

  @Test
  void theClockOfAnAnsweredRequestDoesNotEndAWorkerThatTookALaterOneOfTheSameId() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);
    worker.channel().toolCalling(new JsonInteger(FIRST_TOOL_CALL_ID));
    front.awaitTimers(Duration.ofSeconds(WAIT_TIMEOUT_SECONDS), FIRST_TIMER_COUNT);
    front.reply(worker, result("1", "{\"tools\":[]}"));
    front.await(1);
    // A client may use an id again once its request is answered.
    front.send(request("1", "ae/tool/list", ""));
    front.take(worker);
    worker.channel().toolCalling(new JsonInteger(FIRST_TOOL_CALL_ID));
    front.awaitTimers(Duration.ofSeconds(WAIT_TIMEOUT_SECONDS), SECOND_TIMER_COUNT);

    front.fireOldest(Duration.ofSeconds(30));
    assertFalse(worker.destroyed());
    front.fireOldest(Duration.ofSeconds(30));

    assertTrue(worker.destroyed());
  }

  /// A move of a point of session 1's handle to a position.
  private static String moveTo(int index, int x) {
    return notification(
        "ae/tool/move",
        "{\"session\":\"1\",\"handle\":\"corner\",\"index\":"
            + index
            + ",\"position\":["
            + x
            + ",0,0]}");
  }

  @Test
  void movesOfTwoPointsOfASessionEachTakeThePlaceOfTheirOwnUnsentMove() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("0", "ae/tool/list", ""));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    front.send(moveTo(0, 1));
    front.send(moveTo(1, 2));
    front.send(moveTo(0, 3));
    front.send(moveTo(1, 4));
    front.send(request("5", "ae/tool/list", ""));

    assertEquals(moveTo(0, 3), front.take(worker));
    assertEquals(moveTo(1, 4), front.take(worker));
    assertEquals(request("5", "ae/tool/list", ""), front.take(worker));
  }

  @Test
  void aCancelThatFillsAQueueExactlyToTheBoundGoesAheadOfWhatItHolds() throws Exception {
    var front = Front.initialized(BOUND);
    String cancel = notification("$/cancelRequest", "{\"id\":1}");
    front.send(request("1", "textDocument/hover", "{}"));
    front.take(front.compile());
    String rest = padded("2", "textDocument/hover", (int) BOUND - cancel.length());
    front.send(rest);

    front.send(cancel);

    assertEquals(List.of(), front.waiting());
    assertEquals(cancel, front.take(front.compile()));
    assertEquals(rest, front.take(front.compile()));
  }

  @Test
  void aMoveWhileTheDocumentsWaitForTheirTextGoesToAWorker() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    front.send("not json");
    front.send(move("1", "corner", 0));
    assertEquals("unreadable", front.take(compile));
    compile.channel().resynchronizing();

    var next = front.ask(compile);

    assertEquals(
        List.of(
            error("null", -32700, "Parse error"), "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}"),
        front.waiting());
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(move("1", "corner", 0), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void aChildThatTakesTheEndedOnesPlaceIsHandedNothingBeforeItAsks() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("0", "ae/tool/list", ""));
    var first = front.worker();
    front.take(first);
    front.take(first);
    // The worker asks for its next input while its queue is empty, then the queue overflows.
    var asked = front.ask(first);
    front.send(padded("9", "ae/job/list", (int) BOUND + 1));
    assertEquals("end", Front.within(asked::get));

    front.send(request("3", "ae/tool/list", ""));
    front.send(request("4", "ae/tool/list", ""));
    var second = front.children.awaitReplacement(first);
    front.take(second);
    assertEquals(request("3", "ae/tool/list", ""), front.take(second));
    front.send(notification("$/cancelRequest", "{\"id\":4}"));

    // Request 4 waited in the queue, since the new worker had asked for one input alone.
    assertEquals(error("4", -32800, "Request cancelled"), front.waiting().getLast());
  }

  @Test
  void aCompileProcessThatEndsBeforeInitializeIsReplacedByTheNextRequestAndBegunOnce()
      throws Exception {
    var front = new Front(BOUND);
    var first = front.compile();
    first.exit();
    // Before initialize the router publishes no stop. Destruction confirms it acted on EOF.
    first.awaitDestroyed();

    front.send(request("1", "initialize", "{\"rootUri\":\"file:///site\"}"));
    front.send(request("2", "textDocument/hover", "{}"));

    // Nothing is sent before the answer to initialize.
    assertEquals(1, front.waiting().size());
    assertTrue(front.waiting().getFirst().startsWith("{\"id\":1,"));
    assertEquals(2, front.children.of(Launcher.Role.COMPILE).size());
    assertEquals("begin", front.take(front.compile()));
    assertEquals("activate", front.take(front.compile()));
    assertEquals(request("2", "textDocument/hover", "{}"), front.take(front.compile()));
  }

  @Test
  void aStartAnsweredWithItsJobHoldsToolRequestsBack(@TempDir Path site) throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(BOUND, ledger);
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);

      String job = "a".repeat(JOB_IDENTIFIER_LENGTH);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(FIRST_TOOL_CALL_ID), job);
        return null;
      });
      front.reply(
          worker, result("1", "{\"directory\":\".ae/jobs/" + job + "/\",\"job\":\"" + job + "\"}"));
      front.await(ONE_EXPECTED_MESSAGE);
      front.send(request("2", "ae/tool/begin", "{}"));

      assertEquals(
          error("2", JOB_RUNNING_ERROR_CODE, "Job running", "{\"job\":\"" + job + "\"}"),
          front.waiting().get(SECOND_MESSAGE_INDEX));
      front.router.finish();
    }
  }

  @Test
  void aStartWhoseAnswerIsTooLargeIsAnsweredWithAnErrorAndHoldsNoToolRequestBack()
      throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/job/start", "{}"));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    front.reply(worker, result("1", "\"" + "x".repeat((int) BOUND) + "\""));
    front.await(1);
    front.send(request("2", "ae/tool/begin", "{}"));

    assertEquals(request("2", "ae/tool/begin", "{}"), front.take(worker));
  }

  @Test
  void aWorkerTimeoutAfterSessionEndLeavesTheWorkerForShutdown() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/job/cancel", "{\"job\":\"x\"}"));
    var worker = front.worker();
    front.take(worker);
    front.take(worker);

    front.router.clientEnded();
    front.fire(Duration.ofSeconds(10));

    assertTrue(front.waiting().isEmpty());
    assertFalse(worker.destroyed());
    front.router.finish();
    assertTrue(worker.destroyed());
  }

  @Test
  void aWriterUnblockedAfterTeardownSetsNoTimerOnTheShutScheduler() {
    var scheduler = Executors.newSingleThreadScheduledExecutor();
    var router =
        new Router(
            new TestProtocol(),
            new FakeChildren(),
            Timers.on(scheduler),
            new ClientQueue(),
            new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8),
            BOUND);
    router.start();
    router.clientEnded();
    router.finish();
    scheduler.shutdownNow();

    assertDoesNotThrow(() -> router.writing(0));
  }

  @Test
  void aStalledClientIsEndedWithOneLineHoweverManyChecksFindIt() throws Exception {
    var front = Front.initialized(BOUND);
    var compile = front.compile();
    String large =
        "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\",\"params\":\"" + "x".repeat(600) + "\"}";
    front.reply(compile, large);
    front.reply(compile, large);
    front.await(2);

    front.router.writing(front.client.progress());
    front.router.writing(front.client.progress());
    front.fire(Duration.ofSeconds(30));

    assertEquals(new Router.End(1, Router.Drain.DROP), Front.within(front.router.end()::get));
    assertEquals(1, front.errors.toString(StandardCharsets.UTF_8).lines().count());
  }

  @Test
  void aRequestTooLongForAnyQueueOverflowsTheQueueItsMethodNamesAndTheSessionGoesOn()
      throws Exception {
    var compile = Front.initialized(BOUND);
    var worker = Front.initialized(BOUND);
    var first = compile.compile();

    String pad = "x".repeat((int) BOUND);
    compile.send(request("1", "textDocument/hover", "{\"pad\":\"" + pad + "\"}"));
    worker.send(request("2", "ae/tool/list", "{\"pad\":\"" + pad + "\"}"));

    assertEquals(
        List.of(
            stopped("1", "Compile stopped", "overflow"),
            compileStopped("overflow", 120, "{}"),
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}"),
        compile.waiting());
    assertTrue(first.destroyed());
    assertEquals(2, compile.children.of(Launcher.Role.COMPILE).size());
    assertEquals(
        List.of(stopped("2", "Worker stopped", "overflow"), workerStopped("overflow")),
        worker.await(2));
    assertFalse(worker.compile().destroyed());
    compile.send(request("3", "shutdown", ""));
    assertEquals("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null}", compile.waiting().getLast());
  }

  @Test
  void replacementWaitsForItsResynchronizationControlDespiteAnEarlierStateReport()
      throws Exception {
    var front = Front.initialized(BOUND);
    front.send("not json" + " ".repeat((int) BOUND));
    assertEquals("begin initialized", front.take(front.compile()));
    assertEquals("unreadable", front.take(front.compile()));

    front.compile().channel().resynchronized();
    front.compile().awaitOutputHandled();
    front.send(request("1", "ae/tool/list", ""));
    assertEquals(error("1", -32801, "Content modified"), front.waiting().getLast());
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());

    front.compile().channel().resynchronizationTakenDone();
    assertEquals("unreadable", front.take(front.compile()));
    front.compile().channel().resynchronizationTakenDone();
    assertEquals("activate", front.take(front.compile()));
    var next = front.ask(front.compile());
    front.send(request("2", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("2", "ae/tool/list", ""), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
  }

  @Test
  void malformedOverboundBodyAnswersOnceAndResynchronizesTheReplacement() throws Exception {
    var front = Front.initialized(BOUND);
    var old = front.compile();
    front.send(request("5", "textDocument/hover", "{}"));
    assertEquals(request("5", "textDocument/hover", "{}"), front.take(old));
    front.send(request("6", "textDocument/hover", "{}"));

    front.send("{\"foo\":{\"x\":\"id\"}:123}" + " ".repeat((int) BOUND));
    front.send(request("7", "ae/tool/list", ""));

    assertEquals(
        List.of(
            error("null", -32700, "Parse error"),
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            stopped("5", "Compile stopped", "overflow"),
            stopped("6", "Compile stopped", "overflow"),
            compileStopped("overflow", 120, "{}"),
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}",
            error("7", -32801, "Content modified")),
        front.waiting());
    assertTrue(old.destroyed());
    assertEquals("begin initialized", front.take(front.compile()));
    assertEquals("unreadable", front.take(front.compile()));
    old.channel().resynchronizationTakenDone();
    old.awaitOutputHandled();
    front.send(request("9", "ae/tool/list", ""));
    assertEquals(error("9", -32801, "Content modified"), front.waiting().getLast());
    assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
    front.compile().channel().resynchronizationTakenDone();
    assertEquals("unreadable", front.take(front.compile()));
    front.compile().channel().resynchronizationTakenDone();
    assertEquals("activate", front.take(front.compile()));
    var next = front.ask(front.compile());
    front.send(request("10", "ae/tool/list", ""));
    assertEquals("retained none", front.take(front.worker()));
    assertEquals(request("10", "ae/tool/list", ""), front.take(front.worker()));
    assertStillWaitingForCompileInput(front, next);
    front.send(request("8", "shutdown", ""));
    assertEquals(result("8", "null"), front.waiting().getLast());
  }
}
