package org.assemblyengine.engine.store;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// A sync mod for tests of a fetch, on a free port of 127.0.0.1: it answers `GET /v1/info` with one
/// scripted answer, `POST /v1/snapshot/stream` with a scripted stream sent as chunks, and every
/// other route with 404. It remembers each request as its request line and its `Authorization`
/// header, and the body of each stream request.
public final class StreamingMod implements AutoCloseable {
  /// What the mod does after the last chunk of a stream.
  public enum Ending {
    /// Ends the response, as a mod does after its end frame.
    CLOSE,
    /// Leaves the response open and silent until the mod is closed, as a stalled mod does.
    HOLD_OPEN,
    /// Drops the connection without ending the response, as a mod does that gives up on a write.
    BREAK
  }

  private final HttpServer server;
  private final CountDownLatch released = new CountDownLatch(1);
  private final List<String> requests = new ArrayList<>();
  private final List<byte[]> streamRequests = new ArrayList<>();
  private int infoStatus = 200;
  private byte[] info = new byte[0];
  private int streamStatus = 200;
  private List<byte[]> chunks = List.of();
  private Ending ending = Ending.CLOSE;
  private long pauseMillis;
  private long statusDelayMillis;
  private CountDownLatch statusGate = new CountDownLatch(0);
  private long[] schedule = new long[0];
  private final CountDownLatch closedByReader = new CountDownLatch(1);

  private StreamingMod(HttpServer server) {
    this.server = server;
  }

  /// A mod that answers the info with an empty 200 and has no stream scripted.
  public static StreamingMod start() throws IOException {
    var address = new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0);
    var mod = new StreamingMod(HttpServer.create(address, 0));
    mod.server.createContext("/", mod::answer);
    mod.server.start();
    return mod;
  }

  /// Scripts the answer to `GET /v1/info`.
  public StreamingMod info(int status, byte[] body) {
    synchronized (requests) {
      infoStatus = status;
      info = body;
    }
    return this;
  }

  /// Scripts the answer to `POST /v1/snapshot/stream`: its status and its body, sent in the chunks
  /// given and then ended as `ending` says.
  public StreamingMod stream(int status, List<byte[]> body, Ending after) {
    synchronized (requests) {
      streamStatus = status;
      chunks = List.copyOf(body);
      ending = after;
    }
    return this;
  }

  /// Waits this long before each chunk of a stream after the first, so that a stream takes longer
  /// than the time a reader allows for one line though no line is late.
  public StreamingMod pausing(long milliseconds) {
    synchronized (requests) {
      pauseMillis = milliseconds;
    }
    return this;
  }

  /// Waits this long before it sends the status line of a stream, as a mod does that is slow to
  /// begin to answer.
  public StreamingMod delayingStatus(long milliseconds) {
    synchronized (requests) {
      statusDelayMillis = milliseconds;
    }
    return this;
  }

  /// Holds back the status line of a stream until the latch is counted down, for a test that must
  /// do something while the fetch has asked and has been answered nothing.
  public StreamingMod holdingStatusUntil(CountDownLatch latch) {
    synchronized (requests) {
      statusGate = latch;
    }
    return this;
  }

  /// Writes chunk `i` of a stream no earlier than `milliseconds[i]` after the status line was sent,
  /// for a test that needs lines at set times whatever the reader does between them.
  public StreamingMod writingAt(long... milliseconds) {
    synchronized (requests) {
      schedule = milliseconds.clone();
    }
    return this;
  }

  /// Waits, for at most the time given, until a write of the mod failed because the reader had
  /// closed the connection, and says whether one did.
  public boolean awaitClosedByReader(long milliseconds) throws InterruptedException {
    return closedByReader.await(milliseconds, TimeUnit.MILLISECONDS);
  }

  /// The port the mod listens on.
  public int port() {
    return server.getAddress().getPort();
  }

  /// The requests received, each as a request line, a line feed and the `Authorization` line.
  public List<String> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  /// The bodies of the stream requests received, in the order they came.
  public List<byte[]> streamRequests() {
    synchronized (requests) {
      return List.copyOf(streamRequests);
    }
  }

  private void answer(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getRawPath();
    byte[] body = exchange.getRequestBody().readAllBytes();
    synchronized (requests) {
      requests.add(
          exchange.getRequestMethod()
              + " "
              + path
              + "\nAuthorization: "
              + exchange.getRequestHeaders().getFirst("Authorization"));
      if (path.equals("/v1/snapshot/stream")) {
        streamRequests.add(body);
      }
    }

    if (path.equals("/v1/info") && exchange.getRequestMethod().equals("GET")) {
      send(exchange, infoStatus, info);
    } else if (path.equals("/v1/snapshot/stream") && exchange.getRequestMethod().equals("POST")) {
      stream(exchange);
    } else {
      send(exchange, 404, new byte[0]);
    }
  }

  private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }

  private void stream(HttpExchange exchange) throws IOException {
    List<byte[]> script;
    Ending after;
    long pause;
    long delay;
    int status;
    CountDownLatch gate;
    long[] times;
    synchronized (requests) {
      times = schedule;
      script = chunks;
      after = ending;
      pause = pauseMillis;
      delay = statusDelayMillis;
      status = streamStatus;
      gate = statusGate;
    }

    awaitGate(gate);
    pauseFor(delay);
    exchange.sendResponseHeaders(status, 0);
    OutputStream out = exchange.getResponseBody();
    long begun = System.nanoTime();
    try {
      for (int i = 0; i < script.size(); i++) {
        if (i > 0 && pause > 0) {
          pauseFor(pause);
        }
        if (i < times.length) {
          pauseFor(times[i] - (System.nanoTime() - begun) / 1_000_000);
        }
        out.write(script.get(i));
        out.flush();
      }

      if (after == Ending.HOLD_OPEN) {
        waitForRelease();
      }
    } catch (IOException _) {
      // The reader closed the connection, which is how it cancels a stream.
      closedByReader.countDown();
      return;
    }

    if (after == Ending.BREAK) {
      // A handler that fails leaves the response unfinished and drops the connection, with no
      // terminating chunk for the reader to find.
      throw new IOException("the connection broke");
    }
    out.close();
  }

  private static void awaitGate(CountDownLatch gate) {
    try {
      gate.await(60, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void pauseFor(long milliseconds) {
    try {
      TimeUnit.MILLISECONDS.sleep(milliseconds);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void waitForRelease() {
    try {
      released.await(60, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {
    released.countDown();
    server.stop(0);
  }
}
