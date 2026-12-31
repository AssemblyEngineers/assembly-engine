package org.assemblyengine.serve;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.serve.ServeServer.Streams;

/// Keeps the stuck compile's real deadline, but bounds recovery through the client's reply wait.
public final class CompileDeadlineFixture {
  private static final Duration COMPILE_LIMIT = Duration.ofSeconds(1);
  private final AtomicInteger armedCompileDeadlines = new AtomicInteger();
  private volatile boolean holdCompileDeadlines;

  /// Runs the real front with its job ledger and the supplied real child launcher.
  public int run(Path site, Streams streams, ClientProtocol protocol, Launcher launcher)
      throws IOException {
    var scheduler =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory());
    try {
      var timers = Timers.on(scheduler);
      return ServeServer.runWorld(
          streams,
          protocol,
          launcher,
          site,
          (delay, task) -> {
            if (delay.equals(COMPILE_LIMIT)) {
              if (holdCompileDeadlines) return;
              armedCompileDeadlines.incrementAndGet();
            }
            timers.after(delay, task);
          });
    } finally {
      scheduler.shutdownNow();
    }
  }

  /// Counts compile starts for which the front armed the real test deadline.
  public int armedCompileDeadlines() {
    return armedCompileDeadlines.get();
  }

  /// Lets the compile after the edit run until the test's independent reply deadline.
  public void holdCompileDeadlines() {
    holdCompileDeadlines = true;
  }
}
