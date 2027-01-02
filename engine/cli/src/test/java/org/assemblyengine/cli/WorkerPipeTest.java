package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.engine.core.EngineFault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// How the pipe to a worker ends when the worker closes its output without a reply.
class WorkerPipeTest {
  private static final long INTERRUPT_MILLIS = 20;
  private static final int ATTEMPTS = 1000;

  /// A worker that closes its output without a reply and then takes a while to exit: interruptions
  /// that land while the take waits for that exit must not lose the end of the output.
  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The worker that closes its output is a Unix shell.")
  void anInterruptedWaitForTheExitStillEndsTheTake() throws Exception {
    var worker = new ProcessBuilder("/bin/sh", "-c", "exec 1>&-; sleep 2").start();
    var interrupted = new AtomicBoolean();
    var thrown = new AtomicReference<Throwable>();

    try (var pipe = new WorkerPipe(worker)) {
      var taker =
          Thread.ofPlatform()
              .daemon()
              .start(() -> {
                try {
                  pipe.takeUninterrupted(interrupted);
                } catch (Throwable failure) {
                  thrown.set(failure);
                }
              });
      for (int attempt = 0; attempt < ATTEMPTS && taker.isAlive(); attempt++) {
        taker.interrupt();
        taker.join(INTERRUPT_MILLIS);
      }

      assertFalse(taker.isAlive(), "the take waits forever");
      var fault = assertInstanceOf(EngineFault.class, thrown.get());
      assertEquals("worker_fault", fault.invariant());
      assertEquals("worker ended without a result", fault.getMessage());
      assertTrue(interrupted.get());
    }
  }
}
