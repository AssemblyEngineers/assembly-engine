package org.assemblyengine.cli;

import java.io.Console;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Help.Ansi;

/// The entry point of the `ae` command, which works on the site in the current directory.
public final class Main {
  private Main() {}

  /// Runs `ae` and exits with its status.
  public static void main(String[] arguments) {
    var out = new PrintStream(ProcessStreams.out(), false, StandardCharsets.UTF_8);
    var err = new PrintStream(ProcessStreams.err(), false, StandardCharsets.UTF_8);
    Thread.setDefaultUncaughtExceptionHandler(new UncaughtFaults(err));
    RunLog.start(System.getenv());
    Path site = Path.of(System.getProperty("user.dir"));
    // `ae serve` writes its client from a thread of its own, which a client that reads nothing
    // leaves blocked inside a write. It writes to this stream, which nothing else locks, so the
    // flush of `out` below never waits on that write and the process ends when the session does.
    var protocol = new FileOutputStream(FileDescriptor.out);
    var output = new Ae.Output(out, err, helpColor(), protocol);
    int status =
        RunLog.record(() -> {
          Invocation invocation = Invocation.parse(List.of(arguments));
          FullHeap.prepare(invocation, out, err);
          return Ae.run(invocation, site, System.in, output, Engine.COMPONENT_READ_TIMEOUT, null);
        });
    out.flush();
    err.flush();
    UpdateNotice.ofProcess(List.of(arguments), status).ifPresent(err::print);
    err.flush();
    System.exit(status);
  }

  /// Whether both standard input and standard output are on a terminal. Java tells nothing about
  /// standard error.
  static boolean atTerminal() {
    return Optional.ofNullable(System.console()).map(Console::isTerminal).orElse(false);
  }

  /// Help is styled with ANSI color only on a terminal and only when `NO_COLOR` is unset or empty,
  /// and plain otherwise, so help piped elsewhere is always plain.
  private static Ansi helpColor() {
    return helpColor(
        atTerminal() ? OutputDestination.TERMINAL : OutputDestination.OTHER,
        System.getenv("NO_COLOR"));
  }

  /// The styling of help for a process whose output is a terminal or not, and whose `NO_COLOR`
  /// variable has the value `noColor`, or is unset when that is null.
  static Ansi helpColor(OutputDestination destination, String noColor) {
    return destination == OutputDestination.TERMINAL
            && Objects.requireNonNullElse(noColor, "").isEmpty()
        ? Ansi.ON
        : Ansi.OFF;
  }

  /// Whether output goes to a terminal.
  enum OutputDestination {
    TERMINAL,
    OTHER
  }
}
