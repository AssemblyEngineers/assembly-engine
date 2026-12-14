package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/// Pins the race between the timer and the run: whoever settles it first wins, the timer ends the
/// process only while the run is undecided, and a run the timer has beaten never goes on. The
/// process is never ended here: the tests pass an `end` that records the call.
class TimeLimitTest {
  private static final Duration SHORT = Duration.ofMillis(20);

  @Test
  void aRunDecidedBeforeTheDurationRunsOutIsNeverEnded() throws InterruptedException {
    var ended = new AtomicBoolean();
    var later = new CountDownLatch(1);
    var limit = TimeLimit.arm(Duration.ofMillis(200), () -> ended.set(true));

    limit.decide();
    // A second timer of the same length, armed after the first, runs out after it and so shows that
    // the first has had its chance to end the run.
    TimeLimit.arm(Duration.ofMillis(400), later::countDown);

    assertTrue(later.await(10, TimeUnit.SECONDS), "the later timer ran out");
    assertFalse(ended.get(), "the timer ended a run that was decided");
  }

  @Test
  void decidingTwiceReturnsBothTimes() {
    var limit = TimeLimit.arm(Duration.ofHours(1), () -> {});

    limit.decide();
    limit.decide();
  }

  @Test
  void aRunTheTimerBeatsNeverGoesOn() throws InterruptedException {
    var ended = new CountDownLatch(1);
    var limit = TimeLimit.arm(SHORT, ended::countDown);
    assertTrue(ended.await(10, TimeUnit.SECONDS), "the timer ended the run");

    var returned = new AtomicBoolean();
    Thread run =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              limit.decide();
              returned.set(true);
            });
    run.join(Duration.ofMillis(300));

    assertFalse(returned.get(), "decide returned after the timer had ended the run");
    assertEquals(Thread.State.WAITING, run.getState());
  }
}
