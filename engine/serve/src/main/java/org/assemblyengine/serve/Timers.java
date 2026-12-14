package org.assemblyengine.serve;

import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/// Runs a task once a duration has passed. The front reads no clock: each limit it keeps is a task
/// that runs when the limit is reached and checks whether what it limits is still waiting.
@FunctionalInterface
interface Timers {
  /// Runs `task` once `delay` has passed.
  void after(Duration delay, Runnable task);

  /// Timers on a scheduled executor. A task is never cancelled: it checks, when it runs, whether
  /// there is still something to do.
  static Timers on(ScheduledExecutorService executor) {
    return (delay, task) -> {
      ScheduledFuture<?> _ = executor.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
    };
  }
}
