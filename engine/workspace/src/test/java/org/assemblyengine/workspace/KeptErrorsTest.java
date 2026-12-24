package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

/// Tests what is handed to the uncaught exception handler.
class KeptErrorsTest {
  @Test
  void raisesAnErrorFromInsideEveryWrapperAFuturePutsAroundIt() {
    var error = new OutOfMemoryError("in a task");
    var raised = new ArrayList<Throwable>();
    Thread thread = Thread.currentThread();
    var before = thread.getUncaughtExceptionHandler();
    thread.setUncaughtExceptionHandler((_, thrown) -> raised.add(thrown));
    try {
      KeptErrors.raiseMachineError(new CompletionException(new ExecutionException(error)));

      assertEquals(List.of(error), raised);
    } finally {
      thread.setUncaughtExceptionHandler(before);
    }
  }
}
