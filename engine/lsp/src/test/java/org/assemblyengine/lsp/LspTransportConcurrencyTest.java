package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Tests serialization of competing output frames.
class LspTransportConcurrencyTest {
  @Test
  void concurrentSendsRemainCompleteFrames() throws Throwable {
    var output = new PausingOutputStream();
    var transport = new LspTransport(new ByteArrayInputStream(new byte[0]), output);
    var first = new JsonObject(Map.of("message", new JsonString("first")));
    var second = new JsonObject(Map.of("message", new JsonString("second")));

    var firstTask =
        new FutureTask<Void>(() -> {
          transport.write(first);
          return null;
        });
    var secondTask =
        new FutureTask<Void>(() -> {
          transport.write(second);
          return null;
        });
    var firstSender = new Thread(firstTask, "first-send");
    var secondSender = new Thread(secondTask, "second-send");
    firstSender.setDaemon(true);
    secondSender.setDaemon(true);
    var firstWorker = new Sender(firstSender, firstTask);
    var secondWorker = new Sender(secondSender, secondTask);
    var started = new ArrayList<Sender>();
    var failures = new ArrayList<Throwable>();

    try {
      firstSender.start();
      started.add(firstWorker);
      awaitFirstWrite(output, firstTask);
      secondSender.start();
      started.add(secondWorker);
      awaitCompetition(output, transport, firstWorker, secondWorker);
    } catch (Exception | AssertionError failure) {
      recordFailure(failures, failure);
    } finally {
      output.releaseFirstWrite.countDown();
      if (!failures.isEmpty()) {
        firstSender.interrupt();
        secondSender.interrupt();
      }
      joinWorkers(firstSender, secondSender, failures);
    }

    checkWorkers(started, failures);
    if (!failures.isEmpty()) {
      Throwable primary = failures.getFirst();
      failures.stream().skip(1).forEach(primary::addSuppressed);
      throw primary;
    }

    assertFalse(output.secondWriteObserved());
    var reader =
        new LspTransport(
            new ByteArrayInputStream(output.bytes.toByteArray()), new ByteArrayOutputStream());
    assertInstanceOf(ReadResult.Accepted.class, reader.read().orElseThrow().body());
    assertInstanceOf(ReadResult.Accepted.class, reader.read().orElseThrow().body());
    assertTrue(reader.read().isEmpty());
  }

  private static void checkWorkers(List<Sender> started, List<Throwable> failures) {
    for (Sender worker : started) {
      if (!worker.task().isDone()) {
        continue;
      }
      try {
        worker.task().get();
      } catch (Exception exception) {
        recordFailure(failures, exception);
      }
    }
  }

  private static void recordFailure(List<Throwable> failures, Throwable failure) {
    // Scheduling and final outcome collection can observe the same worker exception.
    Throwable cause =
        failure instanceof ExecutionException execution ? execution.getCause() : failure;
    var observed = new IdentityHashMap<Throwable, Boolean>();
    for (Throwable existing : failures) {
      observed.put(existing, Boolean.TRUE);
    }
    if (!observed.containsKey(cause)) {
      failures.add(cause);
    }
  }

  private static void awaitFirstWrite(PausingOutputStream output, FutureTask<Void> firstTask)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!output.firstWrite.await(10, TimeUnit.MILLISECONDS)) {
      if (firstTask.isDone()) {
        firstTask.get();
        throw new AssertionError("first writer finished before reaching output");
      }
      assertTrue(System.nanoTime() < deadline, "first writer did not reach output");
    }
  }

  private static void awaitCompetition(
      PausingOutputStream output, LspTransport transport, Sender first, Sender second)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var threads = ManagementFactory.getThreadMXBean();
    while (!output.secondWriteObserved()) {
      // Only this transport's monitor, held by the paused sender, establishes competition.
      var waiting = threads.getThreadInfo(second.thread().threadId());
      if (waiting != null
          && waiting.getThreadState() == Thread.State.BLOCKED
          && waiting.getLockOwnerId() == first.thread().threadId()
          && waiting.getLockInfo() != null
          && waiting.getLockInfo().getClassName().equals(transport.getClass().getName())
          && waiting.getLockInfo().getIdentityHashCode() == System.identityHashCode(transport)) {
        return;
      }

      if (first.task().isDone()) {
        first.task().get();
        throw new AssertionError("first writer finished before release");
      }
      if (second.task().isDone()) {
        second.task().get();
        throw new AssertionError("second writer finished before reaching output");
      }
      assertTrue(System.nanoTime() < deadline, "second writer did not compete");
      Thread.sleep(1);
    }
  }

  private static void joinWorkers(Thread first, Thread second, List<Throwable> failures) {
    boolean interrupted = Thread.interrupted();
    interrupted |= failures.stream().anyMatch(InterruptedException.class::isInstance);
    if (interrupted) {
      first.interrupt();
      second.interrupt();
    }

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    for (Thread worker : new Thread[] {first, second}) {
      while (worker.isAlive() && System.nanoTime() < deadline) {
        try {
          worker.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
        } catch (InterruptedException exception) {
          interrupted = true;
          first.interrupt();
          second.interrupt();
        }
      }
    }
    interrupted |= Thread.interrupted();
    if (interrupted) {
      recordFailure(failures, new InterruptedException("interrupted during writer cleanup"));
      Thread.currentThread().interrupt();
    }
    if (first.isAlive()) {
      recordFailure(failures, new AssertionError("first writer survived cleanup"));
    }
    if (second.isAlive()) {
      recordFailure(failures, new AssertionError("second writer survived cleanup"));
    }
  }

  /// Keeps each sender's thread and final result together.
  private record Sender(Thread thread, FutureTask<Void> task) {}

  /// Pauses the first frame after its first output fragment.
  private static final class PausingOutputStream extends OutputStream {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final CountDownLatch firstWrite = new CountDownLatch(1);
    private final CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    private final CountDownLatch secondWrite = new CountDownLatch(1);
    private boolean firstWritePaused;

    @Override
    public void write(byte[] values, int offset, int length) {
      if (Thread.currentThread().getName().equals("first-send") && !firstWritePaused) {
        firstWritePaused = true;
        bytes.write(values, offset, length);
        firstWrite.countDown();
        try {
          if (!releaseFirstWrite.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("first writer was not released");
          }
        } catch (InterruptedException exception) {
          Thread.currentThread().interrupt();
          throw new AssertionError(exception);
        }
        return;
      }
      if (Thread.currentThread().getName().equals("second-send")
          && releaseFirstWrite.getCount() != 0) {
        secondWrite.countDown();
      }
      bytes.write(values, offset, length);
    }

    @Override
    public void write(int value) {
      bytes.write(value);
    }

    private boolean secondWriteObserved() {
      return secondWrite.getCount() == 0;
    }
  }
}
