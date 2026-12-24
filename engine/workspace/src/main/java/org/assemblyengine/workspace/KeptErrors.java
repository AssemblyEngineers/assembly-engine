package org.assemblyengine.workspace;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/// Hands an error that a task, a future or a `finally` block would keep from its thread to that
/// thread's uncaught exception handler, which in a session's process ends the process. A session
/// that lost a task to an error goes on waiting for it, and after a failure of the virtual machine
/// nothing in the process can be trusted.
public final class KeptErrors {
  private KeptErrors() {}

  /// Loads this class and the classes it looks for. A session does so as it starts, while there is
  /// memory for it: the first use of a class runs the class loader, which a process that has run
  /// out cannot.
  public static void load() {
    raiseMachineError(new CompletionException(new ExecutionException(new Exception())));
  }

  /// Raises what was thrown when it is an error, or wraps one as a future does. Anything else is
  /// left to the caller.
  public static void raise(Throwable thrown) {
    if (cause(thrown) instanceof Error error) {
      hand(error);
    }
  }

  /// Raises a failure of the virtual machine alone, for a caller that already ends its session with
  /// any other error.
  public static void raiseMachineError(Throwable thrown) {
    if (cause(thrown) instanceof VirtualMachineError error) {
      hand(error);
    }
  }

  /// What a task threw, without the exceptions a future wraps it in.
  private static Throwable cause(Throwable thrown) {
    Throwable cause = thrown;
    while ((cause instanceof CompletionException || cause instanceof ExecutionException)
        && cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause;
  }

  private static void hand(Error error) {
    Thread thread = Thread.currentThread();
    thread.getUncaughtExceptionHandler().uncaughtException(thread, error);
  }
}
