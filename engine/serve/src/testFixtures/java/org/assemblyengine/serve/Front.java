package org.assemblyengine.serve;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;

/// A front for a test: the router over fake children, timers the test fires by hand, and the client
/// queue, which nothing writes, so the test reads what waits in it.
final class Front {
  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final JobLedger NO_LEDGER = null;

  /// Runs each task on a daemon thread of its own. A wait on a pipe may never end, and a test
  /// leaves such waits behind; on the common pool they would take every thread it has on a machine
  /// with few processors, and the next test's waits would never start.
  static final Executor OWN_THREAD =
      task -> Thread.ofPlatform().daemon().name("ae-serve-test-wait").start(task);

  final FakeChildren children = new FakeChildren();
  final ClientQueue client = new ClientQueue();
  final ByteArrayOutputStream errors = new ByteArrayOutputStream();
  final Router router;
  private final List<Timer> timers = new ArrayList<>();

  /// A timer that has not run.
  private record Timer(Duration delay, Runnable task) {}

  /// A front whose queues hold at most `bound` bytes of message body, its compile process started.
  Front(long bound) {
    this(bound, NO_LEDGER);
  }

  /// A front with a session ledger for job tests.
  Front(long bound, JobLedger ledger) {
    this(bound, ledger, JobLedger::register);
  }

  Front(long bound, JobLedger ledger, Router.JobStorage storage) {
    router =
        new Router(
            new TestProtocol(),
            children,
            this::schedule,
            client,
            new PrintStream(errors, true, StandardCharsets.UTF_8),
            bound,
            ledger,
            storage);
    router.start();
  }

  /// A front that has answered `initialize` and relayed `initialized`, with its compile process
  /// past both.
  static Front initialized(long bound) throws Exception {
    return initialized(bound, NO_LEDGER);
  }

  /// A ready front with a session ledger for job tests.
  static Front initialized(long bound, JobLedger ledger) throws Exception {
    return initialized(bound, ledger, JobLedger::register);
  }

  static Front initialized(long bound, JobLedger ledger, Router.JobStorage storage)
      throws Exception {
    var front = new Front(bound, ledger, storage);
    front.send(
        "{\"jsonrpc\":\"2.0\",\"id\":\"init\",\"method\":\"initialize\",\"params\":{\"rootUri\":\"file:///site\"}}");
    front.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    var compile = front.compile();
    front.take(compile);
    front.take(compile);
    front.read();
    return front;
  }

  private synchronized void schedule(Duration delay, Runnable task) {
    timers.add(new Timer(delay, task));
    notifyAll();
  }

  synchronized void awaitTimers(Duration delay, int count) throws InterruptedException {
    int attempts = 0;
    while (timers.stream().filter(timer -> timer.delay().equals(delay)).count() < count
        && attempts++ < 10) wait(WAIT.toMillis() / 10);
    if (timers.stream().filter(timer -> timer.delay().equals(delay)).count() < count) {
      throw new AssertionError("timer was not scheduled");
    }
  }

  /// Runs every timer of this delay that has not run.
  void fire(Duration delay) {
    List<Timer> due;
    synchronized (this) {
      due = timers.stream().filter(timer -> timer.delay().equals(delay)).toList();
      timers.removeAll(due);
    }
    due.forEach(timer -> timer.task().run());
  }

  /// Runs the first timer of this delay that has not run, the one set earliest.
  void fireOldest(Duration delay) {
    Timer oldest;
    synchronized (this) {
      oldest =
          timers.stream().filter(timer -> timer.delay().equals(delay)).findFirst().orElseThrow();
      timers.remove(oldest);
    }
    oldest.task().run();
  }

  /// The client sends a message.
  void send(String message) {
    router.fromClient(message.getBytes(StandardCharsets.UTF_8));
  }

  /// The compile process started last.
  FakeChildren.FakeChild compile() {
    return children.last(Launcher.Role.COMPILE);
  }

  /// The worker started last.
  FakeChildren.FakeChild worker() {
    return children.last(Launcher.Role.WORKER);
  }

  /// The child takes its next input, written as the body of a message, `begin`, `begin
  /// initialized`, `unreadable` or `retained <snapshot or none>`, with ` blocked` after it when no
  /// compile may run.
  String take(FakeChildren.FakeChild child) throws Exception {
    return describe(delivery(child));
  }

  /// The child takes its next input, as it was handed.
  Delivery delivery(FakeChildren.FakeChild child) throws Exception {
    return within(() -> child.channel().take().orElseThrow());
  }

  /// The child asks for its next input, and takes it whenever one comes, on a thread of its own.
  CompletableFuture<String> takeLater(FakeChildren.FakeChild child) {
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            return child.channel().take().map(Front::describe).orElse("end");
          } catch (IOException failure) {
            return "end";
          }
        },
        OWN_THREAD);
  }

  /// Waits until the front has acted on what a child or a client sent from another thread. The
  /// front acts on each frame as its pump reads it, so a short wait is enough for a test.
  static void settle() throws InterruptedException {
    Thread.sleep(200);
  }

  static String describe(Delivery delivery) {
    return switch (delivery) {
      case Delivery.Message message -> new String(message.body(), StandardCharsets.UTF_8);
      case Delivery.Begin begin -> begin.initialized() ? "begin initialized" : "begin";
      case Delivery.Unreadable _ -> "unreadable";
      case Delivery.Activate _ -> "activate";
      case Delivery.Completed _ -> "completed";
      case Delivery.Retained retained ->
          "retained " + retained.snapshot().orElse("none") + (retained.blocked() ? " blocked" : "");
    };
  }

  /// The child sends a message for the client.
  void reply(FakeChildren.FakeChild child, String message) throws IOException {
    if (!(CanonicalJson.readValue(message.getBytes(StandardCharsets.UTF_8))
        instanceof ReadResult.Accepted(JsonObject value))) {
      throw new IllegalArgumentException("not a JSON object: " + message);
    }
    child.channel().send(value);
  }

  /// What waits for the client, first to last.
  List<String> waiting() {
    return client.waiting().stream().map(body -> new String(body, StandardCharsets.UTF_8)).toList();
  }

  /// Waits until at least `count` messages wait for the client, and returns them.
  List<String> await(int count) throws Exception {
    long rounds = WAIT.toMillis() / 10;
    for (long round = 0; round < rounds && waiting().size() < count; round++) {
      Thread.sleep(10);
    }
    if (waiting().size() < count) {
      throw new AssertionError("expected " + count + " messages for the client, got " + waiting());
    }
    return waiting();
  }

  /// Waits until the last message waiting for the client is this one, and returns all that wait.
  List<String> awaitLast(String message) throws Exception {
    long rounds = WAIT.toMillis() / 10;
    for (long round = 0;
        round < rounds && (waiting().isEmpty() || !waiting().getLast().equals(message));
        round++) {
      Thread.sleep(10);
    }
    return waiting();
  }

  /// The client reads the first message waiting for it.
  String read() throws Exception {
    await(1);
    Optional<byte[]> next = client.next();
    client.written();
    return new String(next.orElseThrow(), StandardCharsets.UTF_8);
  }

  /// Runs an action that waits on a pipe, failing the test when it waits too long.
  static <T> T within(Waiting<T> action) throws Exception {
    var future =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return action.get();
              } catch (Exception failure) {
                throw new IllegalStateException(failure);
              }
            },
            OWN_THREAD);
    try {
      return future.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException | ExecutionException failure) {
      future.cancel(true);
      throw new AssertionError("the wait failed or took too long", failure);
    }
  }

  /// An action that waits on a pipe.
  @FunctionalInterface
  interface Waiting<T> {
    T get() throws Exception;
  }

  /// A request message.
  static String request(String id, String method, String params) {
    return "{\"jsonrpc\":\"2.0\",\"id\":"
        + id
        + ",\"method\":\""
        + method
        + "\""
        + (params.isEmpty() ? "" : ",\"params\":" + params)
        + "}";
  }

  /// A notification message.
  static String notification(String method, String params) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\""
        + method
        + "\""
        + (params.isEmpty() ? "" : ",\"params\":" + params)
        + "}";
  }

  /// A move of a tool session's handle.
  static String move(String session, String handle, int index) {
    return notification(
        "ae/tool/move",
        "{\"session\":\""
            + session
            + "\",\"handle\":\""
            + handle
            + "\",\"index\":"
            + index
            + ",\"position\":[0,0,0]}");
  }

  /// A response of a child, canonical.
  static String result(String id, String result) {
    return "{\"id\":" + id + ",\"jsonrpc\":\"2.0\",\"result\":" + result + "}";
  }
}
