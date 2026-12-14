package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.junit.jupiter.api.Test;

/// Compile cancellation does not break the shared pipe or lose a run's lifecycle reports.
class CompileRunReportsTest {
  private static final int WAIT_SECONDS = 5;
  private static final int RUN = 1;
  private static final JsonObject REPLY = new JsonObject(Map.of());

  /// When cancellation interrupts the reporting worker relative to its wait for the write turn.
  private enum Cancellation {
    BEFORE_WAIT,
    DURING_WAIT
  }

  @Test
  void anAlreadyInterruptedWorkerCanReportItsStart() throws Exception {
    survivesInterruption(
        channel -> channel.compileStarted(RUN, Map.of(), "snapshot"),
        new Controls.Started(RUN, REPLY, Optional.of("snapshot")),
        Cancellation.BEFORE_WAIT);
  }

  @Test
  void interruptingAWorkerWaitingToReportItsEndLeavesThePipeOpen() throws Exception {
    survivesInterruption(
        channel -> channel.compileEnded(RUN), new Controls.Ended(RUN), Cancellation.DURING_WAIT);
  }

  /// Holds another frame open while the compile worker observes its cancellation interrupt.
  private static void survivesInterruption(
      Report report, Controls.Report expected, Cancellation cancellation) throws Exception {
    var output = new GatedOutput();
    var initialWait = new CountDownLatch(1);
    var retryOrFinish = new CountDownLatch(1);
    var channel =
        new ChildChannel(
            InputStream.nullInputStream(),
            output,
            IntUnaryOperator.identity(),
            wait -> {
              switch (wait) {
                case INITIAL -> initialWait.countDown();
                case AFTER_INTERRUPT -> retryOrFinish.countDown();
              }
            });

    var preceding =
        new FutureTask<>(() -> {
          channel.send(REPLY);
          return true;
        });
    var reporting =
        new FutureTask<>(() -> {
          if (cancellation == Cancellation.BEFORE_WAIT) Thread.currentThread().interrupt();
          try {
            report.send(channel);
            return Thread.currentThread().isInterrupted();
          } finally {
            retryOrFinish.countDown();
          }
        });

    Thread.ofPlatform().daemon().start(preceding);
    try {
      assertTrue(output.entered.await(WAIT_SECONDS, TimeUnit.SECONDS));
      Thread reporter = Thread.ofPlatform().daemon().start(reporting);
      if (cancellation == Cancellation.DURING_WAIT) {
        assertTrue(
            initialWait.await(WAIT_SECONDS, TimeUnit.SECONDS), "report never reached its wait");
        reporter.interrupt();
      }
      // If the report skips the retry, let it finish writing before releasing the first payload.
      assertTrue(
          retryOrFinish.await(WAIT_SECONDS, TimeUnit.SECONDS),
          "report neither retried nor finished");
      output.release.countDown();

      assertTrue(reporting.get(WAIT_SECONDS, TimeUnit.SECONDS), "the worker lost its interrupt");
      assertTrue(preceding.get(WAIT_SECONDS, TimeUnit.SECONDS));
      channel.send(REPLY);
      try (var frames = new ByteArrayInputStream(output.toByteArray())) {
        requireReply(frames);
        var run =
            assertInstanceOf(
                Frames.Control.class, Frames.read(frames, Long.MAX_VALUE).orElseThrow());
        assertEquals(expected, Controls.report(run.value()));
        requireReply(frames);
        assertEquals(Optional.empty(), Frames.read(frames, Long.MAX_VALUE));
      }
    } finally {
      output.release.countDown();
      channel.close();
    }
  }

  /// Checks that a client message still carries its exact payload.
  private static void requireReply(ByteArrayInputStream frames) throws IOException {
    var reply =
        assertInstanceOf(Frames.Message.class, Frames.read(frames, Long.MAX_VALUE).orElseThrow());
    assertArrayEquals(CanonicalJson.write(REPLY), reply.body());
  }

  /// Writes one compile run report.
  private interface Report {
    void send(ChildChannel channel) throws IOException;
  }

  /// Holds the first frame between its header and payload without locking out another writer.
  private static final class GatedOutput extends ByteArrayOutputStream {
    final CountDownLatch entered = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);

    @Override
    public void write(byte[] bytes) throws IOException {
      super.write(bytes);
      if (entered.getCount() == 0) return;
      entered.countDown();
      try {
        if (!release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
          throw new IOException("test did not release the first frame's payload");
        }
      } catch (InterruptedException cause) {
        Thread.currentThread().interrupt();
        throw new IOException("the first frame was interrupted", cause);
      }
    }
  }
}
