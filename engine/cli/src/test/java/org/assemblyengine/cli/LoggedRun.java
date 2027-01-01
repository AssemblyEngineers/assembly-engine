package org.assemblyengine.cli;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.logging.LogSettings;
import org.assemblyengine.logging.Logging;
import org.slf4j.event.Level;

/// `ae` with a log file and a clock that a test sets, for the tests that need a process of its own.
final class LoggedRun {
  /// How far the clock moves while the command runs.
  static final int TOOK = 1_500;

  private LoggedRun() {}

  /// Takes the log folder or `off`, the time it is, and the arguments of `ae`. In place of those,
  /// `throw` throws an exception that nothing catches, and `throw-in-session` an error, as in a
  /// process of a serve session.
  public static void main(String[] arguments) {
    var now = new AtomicReference<>(Instant.parse(arguments[1]));
    InstantSource clock = now::get;
    var out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
    var err = new PrintStream(System.err, false, StandardCharsets.UTF_8);
    Thread.setDefaultUncaughtExceptionHandler(new UncaughtFaults(err));
    if (!arguments[0].equals("off")) {
      Path home = Path.of(System.getProperty("user.home"));
      Logging.start(new LogSettings(Path.of(arguments[0]), "ae", home, Level.INFO, clock));
    }

    List<String> line = Arrays.asList(arguments).subList(2, arguments.length);
    if (line.equals(List.of("throw"))) throw new IllegalStateException("broken");
    if (line.equals(List.of("throw-in-session"))) {
      UncaughtFaults.serveASession();
      throw new StackOverflowError();
    }
    int status =
        RunLog.record(
            clock,
            () -> {
              int ended = Ae.run(line, Path.of(System.getProperty("user.dir")), out, err);
              now.updateAndGet(time -> time.plusMillis(TOOK));
              return ended;
            });
    out.flush();
    err.flush();
    System.exit(status);
  }
}
