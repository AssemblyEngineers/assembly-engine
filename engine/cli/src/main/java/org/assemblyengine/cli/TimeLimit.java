package org.assemblyengine.cli;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.assemblyengine.logging.Logging;

/// The timer of `ae plan --time-limit`. It is armed when the command line has been accepted and
/// ends the process when the duration runs out before the run is decided. Only the end of the
/// process stops a lowerer that never returns, so the timer ends the process and does not ask the
/// planner to stop. The planner takes no duration and reads no clock.
///
/// The timer and the run settle which of them goes first with one compare-and-set on the state.
/// Whoever moves it off [State#ARMED] wins, so the timer can never end the process after the run is
/// decided, and a run never goes on after the timer has won. The timer thread is a daemon and is
/// left to sleep out its duration after a decided run, since only the compare-and-set matters.
final class TimeLimit {
  /// Where the race between the timer and the run stands.
  private enum State {
    ARMED,
    DECIDED,
    EXPIRED
  }

  private final AtomicReference<State> state = new AtomicReference<>(State.ARMED);

  private TimeLimit() {}

  /// Arms a timer of `limit` that ends the process with exit status 5. The process halts without
  /// running shutdown hooks or flushing a stream, since it has printed nothing and must not.
  static TimeLimit arm(Duration limit) {
    return arm(
        limit,
        () -> {
          try {
            CommandLog.refused("the time limit ran out before the plan was decided");
            Logging.writeOut();
          } finally {
            Runtime.getRuntime().halt(ExitCode.TIMED_OUT.status());
          }
        });
  }

  /// Arms a timer of `limit` that runs `end` when the duration runs out first. A test passes an
  /// `end` that does not end its process.
  static TimeLimit arm(Duration limit, Runnable end) {
    var armed = new TimeLimit();
    Thread.ofPlatform().daemon().name("ae-time-limit").start(() -> armed.expire(limit, end));
    return armed;
  }

  /// Settles that the run is decided: from here the timer has no effect. Returns when the run won.
  /// When the timer won it does not return, because the process is ending, so the run prints and
  /// writes nothing.
  void decide() {
    if (state.compareAndSet(State.ARMED, State.DECIDED)) {
      return;
    }
    if (state.get() == State.EXPIRED) {
      while (true) {
        LockSupport.park();
      }
    }
  }

  /// Waits the duration out, and ends the run if it is still undecided.
  private void expire(Duration limit, Runnable end) {
    try {
      Thread.sleep(limit);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return;
    }
    if (state.compareAndSet(State.ARMED, State.EXPIRED)) {
      end.run();
    }
  }
}
