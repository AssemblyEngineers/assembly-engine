package org.assemblyengine.authoring;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

/// The worker's calls into the code of its parts. It makes one call into any part at a time, so a
/// tool needs no locking, and during a call the thread's context class loader is the part's, as
/// ordinary Java libraries expect.
///
/// A part is ordinary Java and may throw anything, an error or an undeclared checked exception
/// included, and the worker reports it rather than ending with it. So each call runs as a
/// [FutureTask] on the calling thread, and what it threw is read from the task as a value.
final class Calls {
  private final AtomicBoolean calling = new AtomicBoolean();

  /// What a call gave.
  sealed interface Called<T> {
    /// The call returned a value.
    record Gave<T>(T value) implements Called<T> {}

    /// The call returned null.
    record GaveNull<T>() implements Called<T> {}

    /// The call threw.
    record Threw<T>(Throwable thrown) implements Called<T> {}
  }

  /// Calls a part's code with the part's class loader as the thread's context class loader.
  ///
  /// @throws IllegalStateException when another call into a part has not returned, which the
  ///   front's refusal of tool requests during a solve keeps from happening
  <T> Called<T> call(ClassLoader part, Callable<T> call) {
    if (!calling.compareAndSet(false, true)) {
      throw new IllegalStateException("a call into a part began while another had not returned");
    }
    Thread thread = Thread.currentThread();
    ClassLoader before = thread.getContextClassLoader();
    var task = new FutureTask<>(call);
    try {
      thread.setContextClassLoader(part);
      // The task runs here and now, so `get` below does not wait.
      task.run();
    } finally {
      thread.setContextClassLoader(before);
      calling.set(false);
    }

    try {
      T value = task.get();
      return value == null ? new Called.GaveNull<>() : new Called.Gave<>(value);
    } catch (ExecutionException failed) {
      return new Called.Threw<>(Objects.requireNonNull(failed.getCause(), "a failure's cause"));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("a finished call waited", interrupted);
    }
  }
}
