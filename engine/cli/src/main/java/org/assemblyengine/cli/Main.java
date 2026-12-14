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
import picocli.CommandLine.Help.Ansi;

/// The entry point of the `ae` command, which works on the site in the current directory.
public final class Main {
  private Main() {}

  /// Runs `ae` and exits with its status.
  public static void main(String[] arguments) {
    var out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
    var err = new PrintStream(System.err, false, StandardCharsets.UTF_8);
    // A throwable no command caught is an engine fault too. Without this the JVM would exit with
    // status 1, which a script reads as a refusal.
    Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> {
      err.print(Lines.fault(Faults.of(thrown)) + "\n");
      err.flush();
      System.exit(ExitCode.ENGINE_FAULT.status());
    });
    Path site = Path.of(System.getProperty("user.dir"));
    // `ae serve` writes its client from a thread of its own, which a client that reads nothing
    // leaves blocked inside a write. It writes to this stream, which nothing else locks, so the
    // flush of `out` below never waits on that write and the process ends when the session does.
    var protocol = new FileOutputStream(FileDescriptor.out);
    var output = new Ae.Output(out, err, helpColor(), protocol);
    int status = Ae.run(List.of(arguments), site, System.in, output);
    out.flush();
    err.flush();
    System.exit(status);
  }

  /// Help is styled with ANSI color only on a terminal and only when `NO_COLOR` is unset or empty,
  /// and plain otherwise. The console is a terminal only with both standard input and standard
  /// output on one, so help piped elsewhere is always plain.
  private static Ansi helpColor() {
    boolean terminal = Optional.ofNullable(System.console()).map(Console::isTerminal).orElse(false);
    return helpColor(
        terminal ? OutputDestination.TERMINAL : OutputDestination.OTHER, System.getenv("NO_COLOR"));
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
