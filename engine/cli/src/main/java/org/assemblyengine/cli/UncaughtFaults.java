package org.assemblyengine.cli;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import org.assemblyengine.logging.Logging;

/// The uncaught exception handler of an `ae` process and of the processes `ae serve` starts. What
/// nothing caught is an engine fault, and the process ends with that status, where the Java Virtual
/// Machine's own status 1 would read as a refusal.
///
/// In a process that serves a session, an error halts the process: nothing in it can be trusted any
/// more, and an orderly exit could wait on a thread the error ended or run out of memory itself. A
/// session also hands this the errors that its tasks would otherwise keep. The halt waits only a
/// short time for the line that names the error, since a pipe that nobody reads may never take it,
/// and a process with no memory left at all may end without the line. A command that runs once
/// exits in order, so that its shutdown hooks remove the files it was writing.
final class UncaughtFaults implements Thread.UncaughtExceptionHandler {
  // A longer line is cut here, so that a pipe with room to spare takes it at once.
  private static final int LINE_LENGTH = 1000;
  private static final long LINE_WRITTEN_WITHIN_MILLIS = 1000;
  private static final int STATUS = ExitCode.ENGINE_FAULT.status();

  // Made ahead, for a process too short of memory or stack to build the line that names its error.
  private static final byte[] OUT_OF_MEMORY = unbuilt("OutOfMemoryError");
  private static final byte[] STACK_OVERFLOW = unbuilt("StackOverflowError");
  private static final byte[] OTHER = unbuilt("Error");

  // Counted down as a halt begins.
  private static final CountDownLatch HALTING = new CountDownLatch(1);
  // Set for the whole process, once, by what starts a session in it.
  private static volatile boolean session;

  private final PrintStream err;

  /// Reports on the process's standard error.
  UncaughtFaults(PrintStream err) {
    this.err = err;
  }

  /// Says that this process serves a session from now on, and makes ready what a halt needs while
  /// there is memory for it. The first use of a class runs the class loader, which a process that
  /// has run out cannot, so the last resort runs once now, into nothing, and the classes that halt
  /// are asked for. The thread that bounds the wait for the line is made now as well.
  static synchronized void serveASession() {
    if (session) return;
    writeUnbuilt(new PrintStream(OutputStream.nullOutputStream()), new OutOfMemoryError());
    Runtime.getRuntime();
    try {
      Class.forName("java.lang.Shutdown");
    } catch (ClassNotFoundException missing) {
      throw new IllegalStateException("this Java runtime has no java.lang.Shutdown", missing);
    }
    Thread.ofPlatform().daemon().name("ae-halt").start(UncaughtFaults::haltInTime);
    CommandLog.makeReady();
    session = true;
  }

  @Override
  public void uncaughtException(Thread thread, Throwable thrown) {
    if (session && thrown instanceof Error error) {
      halt(error);
    } else {
      if (!FullHeap.report(thrown)) print(Lines.fault(Faults.of(thrown)));
      try {
        CommandLog.uncaught(thrown);
      } finally {
        System.exit(STATUS);
      }
    }
  }

  /// Ends the process for an error. Threads that fail together wait here, so one line is written.
  /// The log file comes second: a process short of memory may have only enough for the line.
  private synchronized void halt(Error error) {
    HALTING.countDown();
    try {
      try {
        if (!FullHeap.report(error)) print(cut(Lines.fault(Faults.of(error))));
      } catch (Error _) {
        writeUnbuilt(err, error);
      }
      CommandLog.uncaught(error);
      Logging.writeOut();
    } finally {
      Runtime.getRuntime().halt(STATUS);
    }
  }

  /// Writes the line made ahead for the error.
  private static void writeUnbuilt(PrintStream to, Error error) {
    // No switch over the types, which would have to link itself here, and that takes memory.
    byte[] line = OTHER;
    if (error instanceof OutOfMemoryError) line = OUT_OF_MEMORY;
    if (error instanceof StackOverflowError) line = STACK_OVERFLOW;
    to.write(line, 0, line.length);
    to.flush();
  }

  /// Ends the process a short time after a halt begins, however far writing the line has come.
  private static void haltInTime() {
    try {
      // Sleeps once while there is memory, since the first sleep of a process loads a class.
      Thread.sleep(1);
      HALTING.await();
      Thread.sleep(LINE_WRITTEN_WITHIN_MILLIS);
    } catch (InterruptedException interrupted) {
      throw new IllegalStateException("nothing interrupts this thread", interrupted);
    } finally {
      Runtime.getRuntime().halt(STATUS);
    }
  }

  private void print(String line) {
    err.print(line + "\n");
    err.flush();
  }

  /// The line up to its greatest length, without half of a surrogate pair at the end.
  private static String cut(String line) {
    if (line.length() <= LINE_LENGTH) return line;
    boolean splits = Character.isHighSurrogate(line.charAt(LINE_LENGTH - 1));
    return line.substring(0, splits ? LINE_LENGTH - 1 : LINE_LENGTH);
  }

  private static byte[] unbuilt(String error) {
    return ("engine fault " + error + "\n").getBytes(StandardCharsets.UTF_8);
  }
}
