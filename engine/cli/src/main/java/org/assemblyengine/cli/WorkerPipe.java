package org.assemblyengine.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineFault;
import org.jspecify.annotations.Nullable;

/// The canonical messages between a command and its worker process. The worker's output is read on
/// a thread of its own, so that waiting for a message can be interrupted.
final class WorkerPipe implements AutoCloseable {
  private static final long CANCEL_SECONDS = 10;

  private final Process child;
  private final BlockingQueue<Received> messages = new LinkedBlockingQueue<>();
  private long serial;
  private @Nullable JsonObject reference;

  /// The worker's next message or a broken pipe.
  private sealed interface Received {
    /// A complete canonical worker message.
    record Message(JsonObject value) implements Received {}

    /// The worker closed its output.
    record Ended() implements Received {}

    /// The worker's output could not be read.
    record Broken(IOException failure) implements Received {}
  }

  /// How a worker answered a request to cancel.
  enum Cancellation {
    /// The worker ended within the time allowed.
    ENDED,
    /// The worker was still running when the time allowed ran out.
    TIMED_OUT
  }

  WorkerPipe(Process child) {
    this.child = child;
    Thread.ofPlatform().daemon().start(this::receive);
  }

  /// A dead idle worker can be replaced before a request. Never retry a dispatched job.
  boolean alive() {
    return child.isAlive();
  }

  /// A fresh compile invalidates the old reference even when the design edit leaves identical
  /// bytes.
  void forgetCapture() {
    reference = null;
  }

  /// Only a listing or a job on this very pipe can establish a reference.
  void stale(Path site, JsonObject capture, Map<String, JsonValue> members) throws IOException {
    var frame = new LinkedHashMap<>(members);
    if (reference == null) {
      reference =
          new JsonObject(
              Map.of(
                  "serial", new JsonInteger(++serial),
                  "digest", new JsonString(Fingerprint.of(capture).text())));
      frame.put("checkpoint", capture);
    }
    frame.put("capture", Objects.requireNonNull(reference));
    request(site, frame);
  }

  /// A session can leave this process idle for an arbitrary time between commands.
  void releaseCapture(AtomicBoolean interrupted) throws IOException {
    forgetCapture();
    send(Map.of("releaseCapture", JsonNull.NULL));
    if (!JsonNull.NULL.equals(takeUninterrupted(interrupted).members().get("released"))) {
      throw new IOException("worker did not release its capture");
    }
  }

  /// Use the physical root pinned before capture, even when the worker started in another site.
  void request(Path site, Map<String, JsonValue> members) throws IOException {
    var frame = new LinkedHashMap<>(members);
    frame.put("site", new JsonString(site.toString()));
    send(frame);
  }

  /// Writes one complete canonical request to the worker.
  void send(Map<String, JsonValue> members) throws IOException {
    var output = child.getOutputStream();
    output.write(CanonicalJson.write(new JsonObject(members)));
    output.write('\n');
    output.flush();
  }

  /// The next message, waiting for it until the thread is interrupted.
  JsonObject take() throws IOException, InterruptedException {
    return message(messages.take());
  }

  /// The next message, waiting for it however often the thread is interrupted. Says whether it was.
  JsonObject takeUninterrupted(AtomicBoolean interrupted) throws IOException {
    while (true) {
      try {
        return take();
      } catch (InterruptedException failure) {
        interrupted.set(true);
      }
    }
  }

  /// Asks the worker to cancel and waits for it to end. Throws when it ended with a failure.
  Cancellation cancel() throws IOException {
    IOException pipeFailure = null;
    try {
      send(Map.of("cancel", JsonNull.NULL));
    } catch (IOException failure) {
      pipeFailure = failure;
    }
    try {
      child.onExit().orTimeout(CANCEL_SECONDS, TimeUnit.SECONDS).join();
    } catch (CompletionException failure) {
      if (!(failure.getCause() instanceof TimeoutException)) throw failure;
      if (pipeFailure != null) throw pipeFailure;
      return Cancellation.TIMED_OUT;
    }
    if (child.exitValue() == ExitCode.IO.status()) {
      throw new IOException("worker I/O failure during cancellation");
    }
    if (child.exitValue() != 0)
      throw new EngineFault("worker_fault", "worker ended during cancellation");
    return Cancellation.ENDED;
  }

  /// Ends the worker and waits for it to be gone.
  @Override
  public void close() {
    forgetCapture();
    child.destroyForcibly();
    child.onExit().join();
  }

  /// Reads complete worker messages without blocking interruption of the command thread.
  private void receive() {
    try (var reader =
        new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        var parsed = CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
        if (!(parsed instanceof ReadResult.Accepted accepted)
            || !(accepted.value() instanceof JsonObject object)) break;
        messages.add(new Received.Message(object));
      }
    } catch (IOException failure) {
      messages.add(new Received.Broken(failure));
    } finally {
      messages.add(new Received.Ended());
    }
  }

  /// Requires a message while preserving a pipe failure's cause. The end stays queued, so a take
  /// retried after an interruption of the wait for the worker's exit finds it again.
  private JsonObject message(Received received) throws IOException, InterruptedException {
    return switch (received) {
      case Received.Message message -> message.value();
      case Received.Broken broken -> throw broken.failure();
      case Received.Ended ended -> {
        messages.add(ended);
        int status = child.waitFor();
        if (status == ExitCode.IO.status()) throw new IOException("worker I/O failure");
        throw new EngineFault("worker_fault", "worker ended without a result");
      }
    };
  }
}
