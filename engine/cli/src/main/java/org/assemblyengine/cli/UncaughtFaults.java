package org.assemblyengine.cli;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/// The uncaught exception handler of an `ae` process and of the processes `ae serve` starts. What
/// nothing caught is an engine fault, and the process ends with that status, where the Java Virtual
/// Machine's own status 1 would read as a refusal.
///
/// In a process that serves a session, an error halts the process: nothing in it can be trusted any
/// more, and an orderly exit could wait on a thread the error ended or run out of memory itself. A
/// session also hands this the errors that its tasks would otherwise keep. A command that runs once
/// exits in order, so that its shutdown hooks remove the files it was writing.
final class UncaughtFaults implements Thread.UncaughtExceptionHandler {
  // Made ahead, for a process too short of memory or stack to build the line that names its error.
  private static final byte[] OUT_OF_MEMORY = line("OutOfMemoryError");
  private static final byte[] STACK_OVERFLOW = line("StackOverflowError");
  private static final byte[] OTHER = line("Error");

  // Set for the whole process, once, by what starts a session in it.
  private static volatile boolean session;

  private final PrintStream err;
  private final int status = ExitCode.ENGINE_FAULT.status();

  /// Reports on the process's standard error.
  UncaughtFaults(PrintStream err) {
    this.err = err;
  }

  /// Says that this process serves a session from now on.
  static void serveASession() {
    session = true;
  }

  @Override
  public void uncaughtException(Thread thread, Throwable thrown) {
    if (session && thrown instanceof Error error) {
      halt(error);
    } else {
      report(thrown);
      System.exit(status);
    }
  }

  /// Ends the process for an error. Threads that fail together wait here, so one line is written.
  private synchronized void halt(Error error) {
    try {
      report(error);
    } catch (Error _) {
      byte[] unbuilt =
          switch (error) {
            case OutOfMemoryError _ -> OUT_OF_MEMORY;
            case StackOverflowError _ -> STACK_OVERFLOW;
            default -> OTHER;
          };
      err.write(unbuilt, 0, unbuilt.length);
      err.flush();
    } finally {
      Runtime.getRuntime().halt(status);
    }
  }

  private void report(Throwable thrown) {
    err.print(Lines.fault(Faults.of(thrown)) + "\n");
    err.flush();
  }

  private static byte[] line(String error) {
    return ("engine fault " + error + "\n").getBytes(StandardCharsets.UTF_8);
  }
}
