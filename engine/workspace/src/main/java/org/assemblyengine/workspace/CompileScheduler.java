package org.assemblyengine.workspace;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.engine.editor.EditorResult;

/// Debounces editor compiles and prevents a superseded result from being published.
///
/// A result is published under the scheduler's monitor, so no change accepted under the same
/// monitor can come between the check that the result is current and its publication. Whatever
/// publication hands on to a client is delivered afterwards, outside the monitor.
public final class CompileScheduler implements AutoCloseable {
  private final ScheduledExecutorService timer;
  private final ExecutorService workers;
  private final long delayMillis;
  private final Consumer<CompileResult> publish;
  private final Runnable deliver;
  private long generation;
  private State state = new Idle();
  private boolean closed;

  /// Uses the supplied executors to debounce and publish current compile results. `publish` runs
  /// under the scheduler's monitor; `deliver` runs after it on the same thread, once the monitor is
  /// released, and only for a result that was still current.
  CompileScheduler(
      ScheduledExecutorService timer,
      ExecutorService workers,
      long delayMillis,
      Consumer<CompileResult> publish,
      Runnable deliver) {
    this.timer = timer;
    this.workers = workers;
    this.delayMillis = delayMillis;
    this.publish = publish;
    this.deliver = deliver;
    KeptErrors.load();
  }

  /// Replaces pending work and returns a completion that is cancelled when superseded.
  synchronized CompletableFuture<CompileResult> schedule(Callable<CompileResult> compile) {
    if (closed) {
      throw new IllegalStateException("the compile scheduler is closed");
    }
    generation++;
    cancelPending();
    var completion = new CompletableFuture<CompileResult>();
    var task = new CompileTask(generation, raising(compile), completion);
    ScheduledFuture<?> pending =
        timer.schedule(() -> startRaising(task), delayMillis, TimeUnit.MILLISECONDS);
    state = new Active(pending, task);
    return completion;
  }

  /// The compile, raising a failure of the virtual machine on its own thread, superseded or not: a
  /// task that was cancelled drops what it throws. Any other error is raised only if the compile is
  /// still current, which [CompileTask#done] decides under the monitor.
  private static <T> Callable<T> raising(Callable<T> compile) {
    return () -> {
      try {
        return compile.call();
      } catch (VirtualMachineError error) {
        KeptErrors.raise(error);
        throw error;
      }
    };
  }

  /// Invalidates current work without scheduling a replacement.
  synchronized void invalidate() {
    generation++;
    cancelPending();
  }

  /// Stops pending work without taking ownership of the supplied executors.
  @Override
  public synchronized void close() {
    closed = true;
    generation++;
    cancelPending();
  }

  /// Starts a task on the timer's thread, which would keep an error from it.
  private void startRaising(CompileTask task) {
    try {
      start(task);
    } catch (Error error) {
      KeptErrors.raise(error);
      throw error;
    }
  }

  /// Starts a task only while its generation remains current.
  private synchronized void start(CompileTask task) {
    if (!closed && task.generation == generation) {
      try {
        workers.execute(task);
      } catch (RejectedExecutionException failure) {
        task.completion.completeExceptionally(failure);
      }
    }
  }

  /// Cancels both the debounce and a worker that may already be running.
  private void cancelPending() {
    if (state instanceof Active active) {
      active.pending().cancel(false);
      active.task().cancel(true);
    }
    state = new Idle();
  }

  /// The scheduler either has no work or owns one pending or running compile.
  private sealed interface State permits Idle, Active {}

  /// No compile has been scheduled.
  private record Idle() implements State {}

  /// The debounce and compile task of one generation.
  private record Active(ScheduledFuture<?> pending, CompileTask task) implements State {}

  /// A result paired with the exact open document versions and context generation captured for its
  /// compile.
  public record CompileResult(EditorResult result, Map<String, Integer> versions, int context) {
    public CompileResult {
      versions = Map.copyOf(versions);
    }
  }

  /// A compile's completion is serialized with input invalidation before publication.
  private final class CompileTask extends FutureTask<CompileResult> {
    private final long generation;
    private final CompletableFuture<CompileResult> completion;

    /// Associates a task with the generation and waiter it completes.
    private CompileTask(
        long generation,
        Callable<CompileResult> compile,
        CompletableFuture<CompileResult> completion) {
      super(compile);
      this.generation = generation;
      this.completion = completion;
    }

    @Override
    protected void done() {
      synchronized (CompileScheduler.this) {
        if (closed || generation != CompileScheduler.this.generation || isCancelled()) {
          completion.cancel(false);
          return;
        }
        finish();
      }
      // Cancellation runs this method under the canceller's monitor, and always returns above, so
      // delivery starts only on the thread that published a current result, once it has released
      // the monitor.
      deliver.run();
    }

    /// Publishes only the current successful result and forwards failures to its waiter.
    private void finish() {
      try {
        CompileResult result = get();
        CompletableFuture.completedFuture(result).thenAccept(publish).join();
        completion.complete(result);
      } catch (CancellationException _) {
        completion.cancel(false);
      } catch (CompletionException failure) {
        // Publication threw, and no request may be waiting to hear of it.
        KeptErrors.raise(failure);
        completion.completeExceptionally(failure);
      } catch (ExecutionException failure) {
        // The compile is current. A failure of the machine was raised as it was thrown.
        if (!(failure.getCause() instanceof VirtualMachineError)) KeptErrors.raise(failure);
        completion.completeExceptionally(failure.getCause());
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        completion.completeExceptionally(failure);
      }
    }
  }
}
