package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.assemblyengine.serve.WorkerTestWire;

/// Drives the worker's registration handshake and makes failures on its authoring thread
/// observable.
final class WorkerSolveChannel implements AutoCloseable {
  static final int TIMEOUT_SECONDS = 30;
  private final WorkerTestWire.Pipe toWorker = WorkerTestWire.pipe();
  private final WorkerTestWire.Pipe fromWorker = WorkerTestWire.pipe();
  private final ByteArrayOutputStream transcript = new ByteArrayOutputStream();
  private final CompletableFuture<Void> failure = new CompletableFuture<>();
  private final ChildChannel channel = new ChildChannel(toWorker.input(), recordingOutput());
  private final ThreadPoolExecutor authoring = new AuthoringExecutor();
  private final Path site;
  private volatile Thread authoringThread;

  WorkerSolveChannel(Path site) {
    this.site = site;
  }

  /// Replacement workers restore their records with a fresh tool and catalog cache.
  WorkerJobs newJobs() {
    return new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), authoring);
  }

  ChildChannel channel() {
    return channel;
  }

  /// Registers the expected start, even when other requests are queued on the same worker.
  void acknowledge(long request, String job) throws Exception {
    var received = readAsync(() -> WorkerTestWire.readRegistration(fromWorker.input()));
    var registration = await(received);
    assertEquals(new WorkerTestWire.Registration(new JsonInteger(request), job), registration);
    WorkerTestWire.acknowledge(toWorker.output(), registration.job());
  }

  void acknowledgeDiscard(String job) throws Exception {
    assertEquals(job, await(readAsync(() -> WorkerTestWire.readDiscard(fromWorker.input()))));
    WorkerTestWire.acknowledgeDiscard(toWorker.output(), job);
  }

  void discard(WorkerJobs jobs, JsonObject request, Delivery.Retained retained, String job)
      throws Exception {
    var handled =
        readAsync(() -> {
          jobs.handle(channel, request, retained);
          return null;
        });
    acknowledgeDiscard(job);
    await(handled);
  }

  CompletableFuture<Optional<Delivery>> takeLater() {
    return readAsync(channel::take);
  }

  void awaitTake() throws Exception {
    await(
        readAsync(() -> {
          WorkerTestWire.readTake(fromWorker.input());
          return null;
        }));
  }

  private static <T> CompletableFuture<T> readAsync(Callable<T> read) {
    var received = new CompletableFuture<T>();
    Thread.ofVirtual()
        .start(() -> {
          try {
            received.complete(read.call());
          } catch (Throwable cause) {
            received.completeExceptionally(cause);
          }
        });
    return received;
  }

  /// A barrier on the same queue orders these assertions after result publication.
  void awaitIdle() throws Exception {
    var idle = new CompletableFuture<Void>();
    authoring.execute(() -> idle.complete(null));
    await(idle);
  }

  private <T> T await(CompletableFuture<T> event) throws InterruptedException, ExecutionException {
    try {
      CompletableFuture.anyOf(failure, event).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      if (failure.isDone()) failure.get();
      return event.get();
    } catch (TimeoutException cause) {
      throw new AssertionError("worker event not received. Output: " + transcript(), cause);
    }
  }

  Thread authoringThread() {
    return authoringThread;
  }

  void enqueue(Runnable task) {
    authoring.execute(task);
  }

  byte[] output() {
    return transcript.toByteArray();
  }

  String transcript() {
    return transcript.toString(StandardCharsets.UTF_8);
  }

  JsonObject response(long id) throws IOException {
    return JobRecords.response(output(), id);
  }

  JsonObject message(long id) throws IOException {
    return JobRecords.message(output(), id);
  }

  private FilterOutputStream recordingOutput() {
    return new FilterOutputStream(fromWorker.output()) {
      @Override
      public void write(int value) throws IOException {
        transcript.write(value);
        out.write(value);
      }

      @Override
      public void write(byte[] bytes, int offset, int length) throws IOException {
        transcript.write(bytes, offset, length);
        out.write(bytes, offset, length);
      }
    };
  }

  @Override
  public void close() throws IOException {
    authoring.shutdownNow();
    channel.close();
    fromWorker.input().close();
    toWorker.output().close();
    try {
      assertTrue(
          authoring.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS),
          "authoring executor did not stop");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while stopping the authoring executor", interrupted);
    }
  }

  /// Records thrown task failures before the next authoring operation can run.
  private final class AuthoringExecutor extends ThreadPoolExecutor {
    private AuthoringExecutor() {
      super(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
      setThreadFactory(task -> {
        authoringThread = Thread.ofPlatform().name("worker-solve-test").unstarted(task);
        return authoringThread;
      });
    }

    @Override
    public void execute(Runnable task) {
      super.execute(() -> {
        try {
          task.run();
        } catch (RuntimeException | Error cause) {
          // Publish the cause on this queue's thread before a later barrier can complete.
          failure.completeExceptionally(cause);
        }
      });
    }
  }
}
