package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises the lifetime of saved probes through one compile child's request reader.
class ColumnProbeSessionTest {
  private static final String METHOD = "ae/scene/probeColumns";
  private static final int TIMEOUT_SECONDS = 10;
  private static final String SNAPSHOT =
      "8e309719cf059afc43f1326e21be4f57804b5a4c8377bc61cb578c072b9f8e70";
  private static final String REGISTRY =
      "59af5a56a97b03605c57066674029785c5697c64a344929004337b9b3ea30900";
  private static final String UNREADABLE = "0".repeat(64);
  private static final JsonString HELD = new JsonString("held load");
  private static final JsonString REPLACEMENT = new JsonString("replacement");
  private static final JsonString QUEUED = new JsonString("queued load");
  private static final JsonString EXCESS = new JsonString("excess load");
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "snapshot-store");

  @TempDir Path site;

  @Test
  void storageFailureLeavesTheSameChildAvailableForAnotherProbe() throws Exception {
    copyStored("snapshot-double-slab", ".ae/snapshots/" + SNAPSHOT + ".json");
    copyStored("registry-sturdy", ".ae/registry/" + REGISTRY + ".json");
    // Selection sees the exact name. Opening it as a stored file fails on any permission level.
    Files.createDirectory(site.resolve(".ae/snapshots/" + UNREADABLE + ".json"));

    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newVirtualThreadPerTaskExecutor();
        var operations =
            new EditorOperations(
                EditorContext.start(EditorInputs.NONE),
                new Workspace.Threads(timer, workers),
                CompileReports.NONE,
                EditorOperations.Mode.SERVE);
        var session = new Child(operations, site)) {
      session.send(request(1, METHOD, probe(UNREADABLE)));
      assertEquals(
          JsonRpc.error(new JsonInteger(1), -32803, "Could not read saved probe inputs"),
          session.reply());

      session.send(request(1, METHOD, probe(SNAPSHOT)));
      assertEquals(JsonRpc.result(new JsonInteger(1), slabResult()), session.reply());
      session.finish();
    }
  }

  @Test
  void cancellationInterruptsTheLoadAndReturnsTheWaitingSlotBeforeIdReuse() throws Exception {
    try (var read = new HeldRead();
        var session = new Child(new ProbeOperations(read), site)) {
      session.cancel(1);
      session.send(request(1, METHOD, HELD));
      read.awaitEntry();

      session.send(request(1, METHOD, EXCESS));
      assertEquals(JsonRpc.error(new JsonInteger(1), -32600, "Invalid Request"), session.reply());
      session.send(request(2, METHOD, QUEUED));
      session.send(request(3, METHOD, EXCESS));
      assertEquals(queueFull(3), session.reply());
      assertEquals(List.of(HELD), read.calls());

      session.cancel(2);
      assertEquals(cancelled(2), session.reply());
      session.cancel(1);
      assertEquals(cancelled(1), session.reply());
      read.awaitInterrupt();

      session.send(request(1, METHOD, REPLACEMENT));
      session.send(request(4, METHOD, EXCESS));
      assertEquals(queueFull(4), session.reply());
      assertEquals(List.of(HELD), read.calls());

      read.release();
      assertEquals(JsonRpc.result(new JsonInteger(1), REPLACEMENT), session.reply());
      assertEquals(List.of(HELD, REPLACEMENT), read.calls());
      assertEquals(1, read.peakLoads());
      session.finish();
    }
  }

  @ParameterizedTest
  @EnumSource(End.class)
  void sessionEndInterruptsTheActiveProbeAndClearsTheQueuedProbe(End end) throws Exception {
    try (var read = new HeldRead();
        var session = new Child(new ProbeOperations(read), site)) {
      session.send(request(1, METHOD, HELD));
      Thread worker = read.awaitEntry();
      session.send(request(2, METHOD, QUEUED));
      session.send(request(3, METHOD, EXCESS));
      assertEquals(queueFull(3), session.reply());

      switch (end) {
        case EOF -> session.endInput();
        case SHUTDOWN_AND_EXIT -> session.shutdown();
      }
      session.awaitEnd(end.status);
      read.awaitInterrupt();

      read.release();
      worker.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
      assertFalse(worker.isAlive(), "probe worker stayed open after the child ended");
      assertEquals(List.of(HELD), read.calls());
    }
  }

  @Test
  void anErrorOfTheMachineInACancelledProbeIsRaised() throws Exception {
    var error = new OutOfMemoryError("in a probe");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    ColumnProbeRequests.Read failing =
        _ -> {
          entered.countDown();
          while (release.getCount() != 0) {
            try {
              release.await();
            } catch (InterruptedException ignored) {
              // The probe ignores cancellation, so it fails after its request was answered.
            }
          }
          throw error;
        };
    try (var raised = new Raised();
        var session = new Child(new ProbeOperations(failing), site)) {
      session.send(request(1, METHOD, HELD));
      assertTrue(entered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
      session.cancel(1);
      assertEquals(cancelled(1), session.reply());

      release.countDown();

      assertEquals(error, raised.next());
      session.finish();
    } finally {
      release.countDown();
    }
  }

  @Test
  void anErrorOfTheMachineThatEndsARequestIsRaised() throws Exception {
    var error = new StackOverflowError("in a request");
    var operations =
        new ProbeOperations(
            _ -> new LspSession.Success(JsonNull.NULL),
            Optional.of(CompletableFuture.failedFuture(error)));
    try (var raised = new Raised();
        var session = new Child(operations, site)) {
      session.send(request(1, "ae/scene/failing", JsonNull.NULL));

      assertEquals(error, raised.next());
    }
  }

  @Test
  void anErrorOfTheMachineAfterItsRequestWasCancelledIsRaised() throws Exception {
    var error = new StackOverflowError("in a request");
    var answer = new CompletableFuture<LspSession.Reply>();
    var operations =
        new ProbeOperations(_ -> new LspSession.Success(JsonNull.NULL), Optional.of(answer));
    try (var raised = new Raised();
        var session = new Child(operations, site)) {
      session.send(request(1, "ae/scene/failing", JsonNull.NULL));
      session.cancel(1);
      assertEquals(cancelled(1), session.reply());

      answer.completeExceptionally(error);

      assertEquals(error, raised.next());
      session.finish();
    }
  }

  /// Stands in for the handler that ends a session's process, keeping what is raised to it.
  private static final class Raised implements AutoCloseable {
    private final Thread.UncaughtExceptionHandler before =
        Thread.getDefaultUncaughtExceptionHandler();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();

    private Raised() {
      Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> errors.add(thrown));
    }

    private Throwable next() throws InterruptedException {
      return errors.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
      Thread.setDefaultUncaughtExceptionHandler(before);
    }
  }

  private static JsonObject queueFull(int id) {
    return JsonRpc.error(new JsonInteger(id), -32803, "Column probe queue is full");
  }

  private static JsonObject cancelled(int id) {
    return JsonRpc.error(new JsonInteger(id), -32800, "Request cancelled");
  }

  private void copyStored(String fixture, String relative) throws IOException {
    Path target = site.resolve(relative);
    Files.createDirectories(target.getParent());
    Files.copy(FIXTURES.resolve(fixture).resolve(relative), target);
  }

  private static JsonObject probe(String snapshot) {
    return new JsonObject(
        Map.of(
            "snapshot", new JsonString("sha256:" + snapshot),
            "registry", new JsonString("sha256:" + REGISTRY),
            "columns", new JsonArray(List.of(new JsonObject(column()))),
            "blockIds", new JsonArray(List.of())));
  }

  private static JsonObject slabResult() {
    var observation = new LinkedHashMap<>(column());
    observation.put("block", new JsonString("minecraft:oak_slab"));
    observation.put("status", new JsonString("sturdy"));
    observation.put("y", new JsonInteger(-1));
    return new JsonObject(
        Map.of(
            "snapshot", new JsonString("sha256:" + SNAPSHOT),
            "registry", new JsonString("sha256:" + REGISTRY),
            "dimension", new JsonString("minecraft:overworld"),
            "columns", new JsonArray(List.of(new JsonObject(observation))),
            "blocks", new JsonArray(List.of())));
  }

  private static Map<String, JsonValue> column() {
    return Map.of(
        "x", new JsonInteger(9),
        "z", new JsonInteger(8),
        "minY", new JsonInteger(-2),
        "maxY", new JsonInteger(0));
  }

  private static JsonObject request(int id, String method, JsonValue params) {
    return new JsonObject(
        Map.of(
            "jsonrpc", new JsonString("2.0"),
            "id", new JsonInteger(id),
            "method", new JsonString(method),
            "params", params));
  }

  /// The front can close the pipe directly or ask the child to exit after shutdown.
  private enum End {
    EOF(1),
    SHUTDOWN_AND_EXIT(0);

    final int status;

    End(int status) {
      this.status = status;
    }
  }

  /// Gates a read and its unwinding separately, so releasing the reply cannot hide a second load.
  private static final class HeldRead implements ColumnProbeRequests.Read, AutoCloseable {
    private final BlockingQueue<JsonValue> calls = new LinkedBlockingQueue<>();
    private final CompletableFuture<Thread> active = new CompletableFuture<>();
    private final CountDownLatch interrupted = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();

    @Override
    public LspSession.Reply answer(JsonValue params) throws InterruptedException {
      peak.accumulateAndGet(loads.incrementAndGet(), Math::max);
      try {
        calls.add(params);
        if (HELD.equals(params)) holdFirstRead();
        return new LspSession.Success(params);
      } finally {
        loads.decrementAndGet();
      }
    }

    /// Lets the test hold the worker after it receives the interrupt from the session reader.
    private void holdFirstRead() throws InterruptedException {
      active.complete(Thread.currentThread());
      try {
        awaitRelease();
        throw new AssertionError("probe moved past the held read without an interrupt");
      } catch (InterruptedException failure) {
        interrupted.countDown();
        awaitRelease();
        throw failure;
      }
    }

    List<JsonValue> calls() {
      return List.copyOf(calls);
    }

    int peakLoads() {
      return peak.get();
    }

    Thread awaitEntry() throws Exception {
      return active.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    void awaitInterrupt() throws InterruptedException {
      assertTrue(interrupted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "probe was not interrupted");
    }

    private void awaitRelease() throws InterruptedException {
      assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "test did not release the read");
    }

    void release() {
      release.countDown();
    }

    @Override
    public void close() {
      release();
    }
  }

  /// Supplies a controlled saved read in place of storage while keeping dispatch in the child.
  private record ProbeOperations(
      ColumnProbeRequests.Read read, Optional<CompletableFuture<LspSession.Reply>> answer)
      implements LspSession.Operations {
    ProbeOperations(ColumnProbeRequests.Read read) {
      this(read, Optional.empty());
    }

    @Override
    public Optional<ColumnProbeRequests.Read> columnProbe() {
      return Optional.of(read);
    }

    @Override
    public void initialize(Initialize.Selection selection, LspSession.Output output) {}

    @Override
    public void initialized() {}

    @Override
    public void notification(LspSession.Call call) {}

    @Override
    public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
      return answer;
    }

    @Override
    public void resynchronize() {}

    @Override
    public boolean resynchronizing() {
      return false;
    }
  }

  /// Drives a single child with real envelopes and keeps every reply in wire order.
  private static final class Child implements LspSession.Channel, AutoCloseable {
    private static final LspSession.Frame END =
        new LspSession.Frame(new ReadResult.Accepted(JsonNull.NULL));
    private static final JsonObject CLOSED = new JsonObject(Map.of());
    private final BlockingQueue<LspSession.Input> input = new LinkedBlockingQueue<>();
    private final BlockingQueue<JsonObject> output = new LinkedBlockingQueue<>();
    private final FutureTask<Integer> status;

    Child(LspSession.Operations operations, Path site) {
      var params = new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())));
      var selection = Initialize.read(params).orElseThrow();
      input.add(new LspSession.Begin(selection, false, Optional.empty()));
      status = new FutureTask<>(() -> new LspSession(this, operations).run());
      Thread.ofVirtual().start(status);
    }

    void send(JsonObject message) {
      input.add(new LspSession.Frame(CanonicalJson.readValue(CanonicalJson.write(message))));
    }

    void cancel(int id) {
      send(
          JsonRpc.notification(
              "$/cancelRequest", new JsonObject(Map.of("id", new JsonInteger(id)))));
    }

    JsonObject reply() throws IOException {
      JsonObject message = receive(output);
      if (CLOSED.equals(message)) throw new AssertionError("compile child closed");
      return message;
    }

    void finish() throws Exception {
      shutdown();
      awaitEnd(0);
    }

    void shutdown() throws IOException {
      send(request(99, "shutdown", JsonNull.NULL));
      assertEquals(JsonRpc.result(new JsonInteger(99), JsonNull.NULL), reply());
      send(JsonRpc.notification("exit"));
    }

    void awaitEnd(int expectedStatus) throws Exception {
      assertEquals(expectedStatus, status.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertEquals(List.of(), List.copyOf(output));
    }

    void endInput() {
      input.add(END);
    }

    @Override
    public Optional<LspSession.Input> read() throws IOException {
      LspSession.Input next = receive(input);
      return END.equals(next) ? Optional.empty() : Optional.of(next);
    }

    @Override
    public void write(JsonObject message) {
      output.add(message);
    }

    @Override
    public void close() {
      endInput();
      output.add(CLOSED);
    }

    private static <T> T receive(BlockingQueue<T> queue) throws IOException {
      try {
        T next = queue.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (next == null) throw new AssertionError("compile child did not exchange a message");
        return next;
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("waiting for a compile child message", interrupted);
      }
    }
  }
}
