package org.assemblyengine.cli;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.ProcessBuilder.Redirect;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.logging.LogSettings;
import org.assemblyengine.logging.Logging;
import org.slf4j.event.Level;
import picocli.CommandLine.Help.Ansi;

/// `ae` with a log file and a clock that a test sets, for the tests that need a process of its own.
final class LoggedRun {
  /// How far the clock moves while the command runs.
  static final int TOOK = 1_500;

  /// The word before the role of a child process.
  static final String CHILD = "child";

  /// A design file that waits in the root of the world until a solve starts its worker.
  static final String HELD = "held.ae";

  /// What the exception of `throw` says.
  static final String MESSAGE = "what the exception says";

  private LoggedRun() {}

  /// Takes the log folder or `off`, the time it is, and the arguments of `ae`. In place of those,
  /// `throw` throws an exception that nothing catches and that is the cause of its own cause,
  /// `throw-in-session` an error, as in a process of a serve session, and `child` with a role runs
  /// that child process. The worker of a solve that `ae` starts has the log and the time of its
  /// parent.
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
    if (line.equals(List.of("throw"))) {
      var thrown = new IllegalStateException(MESSAGE);
      thrown.initCause(new IllegalStateException(MESSAGE, thrown));
      throw thrown;
    }
    if (line.equals(List.of("throw-in-session"))) {
      UncaughtFaults.serveASession();
      throw new StackOverflowError();
    }
    if (line.getFirst().equals(CHILD)) {
      ServeChild.serve(line.subList(1, line.size()).toArray(String[]::new));
      return;
    }
    int status =
        RunLog.record(
            clock,
            () -> {
              int ended = run(line, out, err, List.of(arguments[0], arguments[1]));
              now.updateAndGet(time -> time.plusMillis(TOOK));
              return ended;
            });
    out.flush();
    err.flush();
    System.exit(status);
  }

  /// Runs `ae` with a solve worker that gets the log folder and the time in `log`.
  private static int run(List<String> line, PrintStream out, PrintStream err, List<String> log) {
    try (var workers =
        new StandaloneWorkers(
            (site, _) -> worker(site, log), StandaloneWorkers.Retention.COMMAND)) {
      return Ae.run(
          Invocation.parse(line),
          Path.of(System.getProperty("user.dir")),
          System.in,
          new Ae.Output(out, err, Ansi.OFF, new FileOutputStream(FileDescriptor.out)),
          Engine.COMPONENT_READ_TIMEOUT,
          workers);
    }
  }

  /// Starts the worker as `ae` does, but with this class in place of its entry point. A design in
  /// [#HELD] joins the assembly now, so after the command has read the world.
  private static Process worker(Path site, List<String> log) throws IOException {
    Path held = site.resolve(HELD);
    if (Files.exists(held)) Files.move(held, site.resolve("bay").resolve(HELD));
    var command = command("--add-modules", "ALL-DEFAULT", "--enable-native-access=ALL-UNNAMED");
    command.addAll(log);
    command.addAll(List.of(CHILD, "standalone"));
    return new ProcessBuilder(command)
        .directory(site.toFile())
        .redirectError(Redirect.DISCARD)
        .start();
  }

  /// The command line that starts this class with the options of the JVM, without its arguments.
  static List<String> command(String... options) {
    return command(LoggedRun.class, options);
  }

  /// The command line that starts the program with the options of the JVM, without its arguments.
  static List<String> command(Class<?> program, String... options) {
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(List.of(options));
    command.addAll(List.of("-cp", System.getProperty("java.class.path"), program.getName()));
    return command;
  }
}
