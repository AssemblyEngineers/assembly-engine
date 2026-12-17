package org.assemblyengine.engine.sync;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.engine.core.EngineIoException;
import org.jspecify.annotations.Nullable;

/// The answer of a sync mod to a request that streams: its status, and when the status is 200 the
/// lines of the body one at a time. A line is handed over only when its line feed has come.
///
/// The time allowed for a line is counted from the request for the first, and for each later one
/// from the arrival of the line before it, not from when the reader asks for the next, so a reader
/// that is slow to store a tile does not give a mod more time. A healthy stream never ends within
/// one deadline, so each wait has its own. The mod writes a frame only after the one before it was
/// taken, so the reader holds at most one line and a reader that is slow makes the mod wait. That
/// the time has run out is noted once and stays: a reader that is busy when it does, for as long as
/// the time itself, still takes a line that was waiting for it, and its next wait ends at once.
///
/// The connection closes with the answer, which is how a reader that stops early cancels the
/// stream.
public final class SyncStream implements AutoCloseable {
  /// What the wait for the next line gave.
  public sealed interface Next permits Line, End {}

  /// A whole line, without its line feed. A class rather than a record, since the bytes are an
  /// array that a record should not hold.
  public static final class Line implements Next {
    private final byte[] bytes;

    /// Takes ownership of the bytes, which the caller must not change afterwards.
    Line(byte[] bytes) {
      this.bytes = bytes;
    }

    /// The bytes of the line, which no one may change.
    public byte[] bytes() {
      return bytes;
    }
  }

  /// The body gave no further line.
  public enum End implements Next {
    /// The body ended after a line feed, or before any byte.
    CLOSED,
    /// The connection broke or was reset after a line feed.
    BROKEN,
    /// The body ended or the connection broke in the middle of a line. The bytes of that line are
    /// dropped, since a line is a frame only when its line feed has arrived, but they were sent.
    CUT,
    /// No line came within the time allowed for one, and the connection is still open.
    IDLE
  }

  /// The time a stream may deliver no line, counted from the request and again from the arrival of
  /// each line, before the reader gives up on it. The mod bounds each write it waits for at 60
  /// seconds, and a frame can take it some time to read.
  public static final Duration IDLE = Duration.ofMinutes(10);

  private final HttpClient client;
  private final Duration idle;
  private final String shown;
  // What the pump and the watchdog share with the reader: the one line or end waiting to be taken,
  // whether the time for a line has run out, and which arming of the watchdog is the current one.
  private final Object gate = new Object();
  private @Nullable Next slot;
  private boolean expired;
  private long generation;
  // Set once the stream is closed, after which no time is started: the pump may still be reading a
  // line when close() interrupts it, and a watchdog that line began would outlive the stream by up
  // to the time for a line, holding the client.
  private boolean closed;
  private @Nullable Thread watchdog;
  private @Nullable Thread pump;
  private volatile @Nullable CompletableFuture<HttpResponse<BodyQueue>> pending;
  private @Nullable HttpResponse<BodyQueue> response;

  private SyncStream(HttpClient client, Duration idle, String shown) {
    this.client = client;
    this.idle = idle;
    this.shown = shown;
  }

  /// Sends `POST` of a canonical JSON body to a route's path and waits for the status line, for at
  /// most `idle` from the request, or gives nothing when it has not come. A failure before that
  /// names the address.
  public static Optional<SyncStream> open(
      Servers.Server server, String path, byte[] body, Duration idle) throws EngineIoException {
    String shown = SyncClient.LOOPBACK + server.port() + path;
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(shown))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + server.key())
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();
    HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(SyncClient.CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    var stream = new SyncStream(client, idle, shown);

    try {
      boolean answered = stream.send(request);
      return answered ? Optional.of(stream) : Optional.empty();
    } catch (IOException e) {
      stream.close();
      throw new EngineIoException(shown, "requesting the server", e);
    } catch (InterruptedException e) {
      // The interrupt is the caller's to see, so it is restored before the failure is reported.
      stream.close();
      Thread.currentThread().interrupt();
      throw new EngineIoException(shown, "requesting the server", new InterruptedIOException());
    }
  }

  /// Starts the time for the first line, sends the request, and waits for the status line until
  /// that time has run out. Says whether the status line came; when it did not, the stream is
  /// closed.
  private boolean send(HttpRequest request) throws IOException, InterruptedException {
    arm();
    CompletableFuture<HttpResponse<BodyQueue>> sent =
        client.sendAsync(request, _ -> new BodyQueue());
    pending = sent;
    try {
      response = sent.get();
      return true;
    } catch (CancellationException _) {
      close();
      return false;
    } catch (ExecutionException e) {
      // The client reports a request it was told to give up on as a failure of the exchange, not
      // as a cancellation, so the clock decides which it was.
      if (timedOut()) {
        close();
        return false;
      }
      throw SyncClient.failed(e);
    }
  }

  /// Whether the time for a line has run out.
  private boolean timedOut() {
    synchronized (gate) {
      return expired;
    }
  }

  /// The HTTP status of the answer.
  public int statusCode() {
    return answer().statusCode();
  }

  /// The answer, which a stream has once its status line has come.
  private HttpResponse<BodyQueue> answer() {
    HttpResponse<BodyQueue> answered = response;
    if (answered == null) {
      throw new IllegalStateException("the stream has no answer before its status line");
    }
    return answered;
  }

  /// The whole body of an answer that is not a stream, which a refusal is, read for at most the
  /// time allowed for a line.
  public byte[] body() throws EngineIoException {
    try {
      CompletableFuture<byte[]> whole = new CompletableFuture<>();
      Thread.ofVirtual()
          .start(() -> {
            try {
              whole.complete(readAll(answer().body()));
            } catch (IOException | InterruptedException e) {
              whole.completeExceptionally(e);
            }
          });

      return whole.get(idle.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      throw new EngineIoException(shown, "reading the answer", new HttpTimeoutException("idle"));
    } catch (ExecutionException e) {
      throw new EngineIoException(shown, "reading the answer", SyncClient.failed(e));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new EngineIoException(shown, "reading the answer", new InterruptedIOException());
    }
  }

  /// The bytes of the body from where it is read to its end.
  private static byte[] readAll(BodyQueue body) throws IOException, InterruptedException {
    var whole = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int read;
    while ((read = body.read(buffer)) >= 0) {
      whole.write(buffer, 0, read);
    }
    return whole.toByteArray();
  }

  /// Waits for the next line of a stream, until the time for it has run out.
  ///
  /// @throws InterruptedException when the calling thread is interrupted, which it leaves to the
  ///   caller to restore
  public Next next() throws InterruptedException {
    if (pump == null) {
      pump = Thread.ofVirtual().start(this::pump);
    }

    synchronized (gate) {
      while (slot == null && !expired) {
        gate.wait();
      }
      Next taken = slot;
      slot = null;
      gate.notifyAll();
      return taken == null ? End.IDLE : taken;
    }
  }

  /// Reads the body and hands over each line, waiting while the reader has not taken the one
  /// before, until the body ends, breaks or the stream is closed.
  private void pump() {
    var line = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    BodyQueue body = answer().body();
    try {
      int read;
      while ((read = body.read(buffer)) >= 0) {
        take(buffer, read, line);
      }
      hand(line.size() == 0 ? End.CLOSED : End.CUT);
    } catch (IOException _) {
      hand(line.size() == 0 ? End.BROKEN : End.CUT);
    } catch (InterruptedException _) {
      // The stream was closed, and no one is left to take what the body would have given.
      Thread.currentThread().interrupt();
    }
  }

  /// Adds the bytes read to the line being made, and hands over each line they complete.
  private void take(byte[] buffer, int read, ByteArrayOutputStream line) {
    for (int i = 0; i < read; i++) {
      if (buffer[i] != '\n') {
        line.write(buffer[i]);
        continue;
      }

      byte[] whole = line.toByteArray();
      line.reset();
      arm();
      hand(new Line(whole));
    }
  }

  /// Puts the next thing for the reader in the slot, once the reader has taken the one before.
  private void hand(Next next) {
    synchronized (gate) {
      try {
        while (slot != null) {
          gate.wait();
        }
        slot = next;
        gate.notifyAll();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /// Starts the time for the next line, in place of the time for this one. The time is kept by a
  /// thread that sleeps it out, since the engine reads no clock, and the thread of an earlier
  /// arming does nothing once a later one has begun.
  private void arm() {
    synchronized (gate) {
      if (closed) {
        return;
      }
      long mine = ++generation;
      Thread earlier = watchdog;
      if (earlier != null) {
        earlier.interrupt();
      }
      watchdog = Thread.ofVirtual().start(() -> runOut(mine));
    }
  }

  /// Sleeps out the time for a line and, if no later line has begun another, ends the wait for the
  /// line and gives up on the request when its status line has not come.
  private void runOut(long armed) {
    try {
      Thread.sleep(idle);
    } catch (InterruptedException e) {
      // A later line began its own time, or the stream was closed.
      Thread.currentThread().interrupt();
      return;
    }

    synchronized (gate) {
      if (armed != generation) {
        return;
      }
      expired = true;
      gate.notifyAll();
    }

    CompletableFuture<HttpResponse<BodyQueue>> waiting = pending;
    if (waiting != null) {
      waiting.cancel(true);
    }
  }

  /// Closes the connection, which cancels a stream still being sent, and stops the clocks.
  @Override
  public void close() {
    synchronized (gate) {
      closed = true;
      generation++;
      Thread timing = watchdog;
      if (timing != null) {
        timing.interrupt();
      }
    }
    Thread reading = pump;
    if (reading != null) {
      reading.interrupt();
    }
    // Shutting the client down closes its connection, so the mod finds its next write failed.
    client.shutdownNow();
  }
}
