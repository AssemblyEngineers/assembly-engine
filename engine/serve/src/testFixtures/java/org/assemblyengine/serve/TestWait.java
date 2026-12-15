package org.assemblyengine.serve;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/// Bounds fixture waits even when unrelated signals wake the waiter.
final class TestWait {
  static final Duration LIMIT = Duration.ofSeconds(10);

  private TestWait() {}

  /// The producer changes the condition and signals under the same monitor.
  static void until(Object monitor, BooleanSupplier ready, String description)
      throws InterruptedException {
    long deadline = System.nanoTime() + LIMIT.toNanos();
    synchronized (monitor) {
      while (!ready.getAsBoolean()) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
          throw new AssertionError("timed out waiting for " + description);
        }
        TimeUnit.NANOSECONDS.timedWait(monitor, remaining);
      }
    }
  }
}
