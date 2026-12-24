package org.assemblyengine.lsp;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.workspace.KeptErrors;

/// Runs saved probes apart from shared compiles, with one running and one waiting per child.
final class ColumnProbeRequests {
  static final String METHOD = "ae/scene/probeColumns";
  private static final int REQUEST_FAILED = -32803;
  private final ThreadPoolExecutor worker =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(1),
          Thread.ofPlatform().daemon().name("ae-column-probe").factory());

  /// The saved-input operation for one site. Filesystem failures belong to the probe's reply.
  @FunctionalInterface
  interface Read {
    /// Reads with the worker's interrupt status available to the storage and index checkpoints.
    Reply answer(JsonValue params) throws IOException, InterruptedException;
  }

  /// Submits without waiting for capacity, returning the cancellation action for this registration.
  Runnable submit(JsonValue params, Read read, BiConsumer<Reply, Throwable> complete) {
    var task = new Task(params, read, complete);
    try {
      worker.execute(task);
    } catch (RejectedExecutionException _) {
      complete.accept(new Failure(REQUEST_FAILED, "Column probe queue is full"), null);
      return () -> {};
    }
    return () -> {
      task.cancel(true);
      // A cancelled waiting probe must give its slot back before the reader takes another input.
      worker.remove(task);
    };
  }

  /// The reader has closed output. Stop dispatch and empty the queue as one executor operation so
  /// interrupting a running probe cannot let another waiting probe start in its place.
  void stop() {
    worker.shutdownNow();
  }

  /// An unreadable input fails one probe. Unexpected failures still reach the session.
  private static Reply answer(JsonValue params, Read read) throws InterruptedException {
    // On shutdown a task already handed to the worker can start with its interrupt set.
    if (Thread.interrupted()) throw new InterruptedException();
    try {
      return read.answer(params);
    } catch (IOException _) {
      // The operating system's message and file paths do not belong in the wire response.
      return new Failure(REQUEST_FAILED, "Could not read saved probe inputs");
    }
  }

  /// The worker remains occupied until the read returns, even if its future is already cancelled.
  private static final class Task extends FutureTask<Reply> {
    private final BiConsumer<Reply, Throwable> complete;

    /// One probe, which hands its reply or its failure to `complete`.
    Task(JsonValue params, Read read, BiConsumer<Reply, Throwable> complete) {
      // A cancelled task drops what it throws, so a failure of the machine is raised here.
      super(() -> {
        try {
          return answer(params, read);
        } catch (Error error) {
          KeptErrors.raiseMachineError(error);
          throw error;
        }
      });
      this.complete = complete;
    }

    @Override
    protected void done() {
      switch (state()) {
        case SUCCESS -> complete.accept(resultNow(), null);
        case FAILED -> complete.accept(null, exceptionNow());
        case CANCELLED -> {
          // The reader already owns cancellation of this reply.
        }
        case RUNNING -> throw new IllegalStateException("probe task has not finished");
      }
    }
  }
}
