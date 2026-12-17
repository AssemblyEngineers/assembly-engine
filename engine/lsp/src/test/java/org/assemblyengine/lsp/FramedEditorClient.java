package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;

/// Runs the framed editor on its own thread, with one compile worker that a scenario can hold.
final class FramedEditorClient implements AutoCloseable {
  private final PipedInputStream serverInput = new PipedInputStream();
  private final PipedOutputStream clientOutput = new PipedOutputStream(serverInput);
  private final PipedInputStream clientInput = new PipedInputStream();
  private final PipedOutputStream serverOutput = new PipedOutputStream(clientInput);
  private final LspTransport transport = new LspTransport(clientInput, clientOutput);
  private final CompileTimer timer = new CompileTimer();
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final ExecutorService io = Executors.newFixedThreadPool(2);
  private final Future<Integer> server;

  FramedEditorClient(EditorInputs inputs) throws IOException {
    var threads = new Workspace.Threads(timer, worker);
    server =
        io.submit(() -> {
          try (serverOutput;
              var operations = new EditorOperations(EditorContext.start(inputs), threads)) {
            return new LspSession(serverInput, serverOutput, operations).run();
          }
        });
  }

  void write(JsonObject frame) throws IOException {
    transport.write(frame);
  }

  void writeBody(byte[] body) throws IOException {
    transport.writeFrame(body);
  }

  JsonObject read() throws Exception {
    var frame = io.submit(transport::read).get(10, TimeUnit.SECONDS);
    if (frame.isEmpty()) {
      return fail(
          "server exited before sending the next frame (status "
              + server.get(5, TimeUnit.SECONDS)
              + ")");
    }
    var accepted = assertInstanceOf(ReadResult.Accepted.class, frame.orElseThrow().body());
    return assertInstanceOf(JsonObject.class, accepted.value());
  }

  void awaitExit() throws Exception {
    assertEquals(0, server.get(5, TimeUnit.SECONDS));
    var trailing = io.submit(transport::read).get(5, TimeUnit.SECONDS);
    assertTrue(trailing.isEmpty(), () -> "unexpected frame after shutdown: " + trailing);
  }

  int scheduledCompiles() {
    return timer.scheduled.get();
  }

  WorkerPause pauseWorker() {
    return new WorkerPause(worker);
  }

  @Override
  public void close() throws IOException {
    // Closing both directions wakes blocked pipe readers before the executor joins.
    try (clientOutput;
        serverInput;
        clientInput) {
      io.shutdownNow();
      timer.shutdownNow();
      worker.shutdownNow();
    } finally {
      assertAll(
          "framed editor executors",
          () -> assertTrue(io.awaitTermination(5, TimeUnit.SECONDS), "framed session and reader"),
          () -> assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS), "compile timer"),
          () -> assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS), "compile worker"));
    }
  }

  /// Counts scheduling at admission, before the debounce could hide an early compile.
  private static final class CompileTimer extends ScheduledThreadPoolExecutor {
    private final AtomicInteger scheduled = new AtomicInteger();

    CompileTimer() {
      super(1);
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
      scheduled.incrementAndGet();
      return super.schedule(command, delay, unit);
    }

    @Override
    public <T> ScheduledFuture<T> schedule(Callable<T> command, long delay, TimeUnit unit) {
      scheduled.incrementAndGet();
      return super.schedule(command, delay, unit);
    }
  }

  /// Keeps queued compiles from running until the scenario has driven the protocol to its barrier.
  static final class WorkerPause implements AutoCloseable {
    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final Future<Void> occupyingWorker;

    WorkerPause(ExecutorService worker) {
      occupyingWorker =
          worker.submit(() -> {
            paused.countDown();
            release.await();
            return null;
          });
    }

    void awaitPaused() throws InterruptedException {
      assertTrue(paused.await(5, TimeUnit.SECONDS), "the compile worker did not reach the pause");
    }

    void resume() throws Exception {
      release.countDown();
      occupyingWorker.get(5, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
      release.countDown();
    }
  }
}
