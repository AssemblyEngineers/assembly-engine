package org.assemblyengine.engine.registry;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// Holds the registry load of one thread at the points where the registry lets a test hold it: once
/// the load has captured its inputs, and before its inspection releases them. The held thread keeps
/// its interrupt, so a test can cancel a compile while it is held.
public final class HeldLoad implements AutoCloseable {
  private static final long LIMIT_SECONDS = 30;

  private final Stop captured = new Stop();
  private final Stop closing = new Stop();

  private HeldLoad() {}

  /// Holds the loads that `thread` makes from now on, until [#close()].
  public static HeldLoad of(Thread thread) {
    var held = new HeldLoad();
    ComponentRegistry.latch =
        new ComponentRegistry.Latch() {
          @Override
          public void captured() {
            if (Thread.currentThread().equals(thread)) held.captured.hold();
          }

          @Override
          public void closing() {
            if (Thread.currentThread().equals(thread)) held.closing.hold();
          }
        };
    return held;
  }

  /// Waits until the thread's load has captured its inputs and stopped there.
  public void awaitCaptured() throws InterruptedException {
    captured.awaitReached();
  }

  /// Lets the load go on after its capture.
  public void releaseCaptured() {
    captured.release();
  }

  /// Waits until the thread's inspection is about to release its inputs and stopped there.
  public void awaitClosing() throws InterruptedException {
    closing.awaitReached();
  }

  /// Lets the inspection release its inputs.
  public void releaseClosing() {
    closing.release();
  }

  /// Stops holding loads, and lets a thread that is still held go on.
  @Override
  public void close() {
    ComponentRegistry.latch = new ComponentRegistry.Latch() {};
    captured.release();
    closing.release();
  }

  /// One point where a thread stops until the test releases it.
  private static final class Stop {
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

    /// Waits for the release, keeping an interrupt that arrives meanwhile for the held code.
    void hold() {
      reached.countDown();
      boolean interrupted = false;
      boolean open = false;
      try {
        while (!open) {
          try {
            open = released.await(LIMIT_SECONDS, TimeUnit.SECONDS);
            if (!open) throw new IllegalStateException("a held load was never released");
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
      } finally {
        if (interrupted) Thread.currentThread().interrupt();
      }
    }

    void awaitReached() throws InterruptedException {
      if (!reached.await(LIMIT_SECONDS, TimeUnit.SECONDS)) {
        throw new IllegalStateException("the load never reached the held point");
      }
    }

    void release() {
      released.countDown();
    }
  }
}
