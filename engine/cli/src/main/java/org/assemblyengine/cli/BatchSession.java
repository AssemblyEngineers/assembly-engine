package org.assemblyengine.cli;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.jspecify.annotations.Nullable;

/// The reader can deliver a cancellation while the command is waiting for the worker. Only the
/// session thread advances the queue, and only one command at a time has the worker.
final class BatchSession {
  private final InputStream input;
  private final OutputStream output;
  private final StandaloneWorkers workers;
  private final Thread owner = Thread.currentThread();
  private final LinkedBlockingQueue<BatchLine> queue = new LinkedBlockingQueue<>();
  private volatile boolean ended;
  private @Nullable Active active;

  /// The only command that can receive an interrupt from the input reader.
  private record Active(String id, Thread thread, boolean solve) {}

  BatchSession(InputStream input, OutputStream output, StandaloneWorkers workers) {
    this.input = input;
    this.output = output;
    this.workers = workers;
  }

  /// The stream owner can leave a blocked writer behind when input closes. Main flushes a different
  /// stream and exits after the worker has been reaped.
  void run() throws IOException {
    if (output instanceof FileOutputStream) BatchOutput.watch(this::stop);
    Thread.ofPlatform().daemon().name("ae-batch-input").start(this::receive);
    try {
      while (!ended) {
        var line = queue.take();
        var reply = line instanceof BatchLine.Request request ? execute(request) : invalid();
        if (!ended) send(reply);
      }
    } catch (InterruptedException interrupted) {
      if (!ended) throw new IOException("batch session interrupted", interrupted);
    } catch (ExecutionException failure) {
      // A full heap is the process's fault to name, with its limit and the way out.
      if (failure.getCause() instanceof OutOfMemoryError full && FullHeap.is(full)) throw full;
      if (!(failure.getCause() instanceof IOException)) {
        throw new IllegalStateException("batch command failed", failure.getCause());
      }
      // A write can discover the disconnected reader before the monitor does.
    }
  }

  private static JsonObject invalid() {
    CommandLog.refused("a line of the batch session is not a request");
    return new JsonObject(Map.of("error", new JsonString("invalid request")));
  }

  /// Read bytes until LF. Decoding through a character reader could silently repair bad UTF-8.
  private void receive() {
    var reader = new BufferedInputStream(input);
    var line = new ByteArrayOutputStream();
    try {
      for (int next; (next = reader.read()) >= 0; ) {
        if (next != '\n') {
          line.write(next);
          continue;
        }
        var message = BatchLine.read(line.toByteArray());
        line.reset();
        if (message instanceof BatchLine.Cancel cancel) cancel(cancel.id());
        else queue.add(message);
      }
    } catch (IOException closed) {
      // A broken input pipe ends the session just like EOF.
      stop();
      return;
    }
    stop();
  }

  /// One fresh thread per command keeps thread locals and interruption out of the next invocation.
  private JsonObject execute(BatchLine.Request request)
      throws InterruptedException, ExecutionException {
    var task = new FutureTask<>(() -> BatchCommand.execute(request, workers));
    var thread = Thread.ofPlatform().daemon().name("ae-batch-command").unstarted(task);
    synchronized (this) {
      if (ended) throw new InterruptedException();
      active = new Active(request.id(), thread, request.command().equals("solve"));
      thread.start();
    }
    try {
      return task.get();
    } finally {
      synchronized (this) {
        active = null;
      }
    }
  }

  private synchronized void cancel(String id) {
    var running = active;
    if (running != null && running.solve() && running.id().equals(id)) running.thread().interrupt();
  }

  /// Never close a lease underneath its owning command. Let it unwind and release its ledger before
  /// the outer session closes the worker.
  private synchronized void stop() {
    if (ended) return;
    ended = true;
    var running = active;
    if (running == null) owner.interrupt();
    else running.thread().interrupt();
  }

  /// Send one complete reply. A client that never reads must not keep the session open after EOF.
  private void send(JsonObject reply) throws InterruptedException, ExecutionException {
    var task =
        new FutureTask<Void>(() -> {
          output.write(CanonicalJson.write(reply));
          output.write('\n');
          output.flush();
          return null;
        });
    Thread.ofPlatform().daemon().name("ae-batch-output").start(task);
    task.get();
  }
}
