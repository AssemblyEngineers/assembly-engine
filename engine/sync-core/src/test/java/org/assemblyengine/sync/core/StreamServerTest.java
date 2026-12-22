package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotStreamRequest;
import org.junit.jupiter.api.Test;

/// Pins the snapshot stream over a real socket: the status, the headers and the chunks of the
/// answer, a client that stops reading or closes the connection, and a server that stops while it
/// streams.
class StreamServerTest {
  private static final StreamTimings QUICK =
      new StreamTimings(Duration.ofMillis(600), Duration.ofMillis(20));
  // For a test in which no write should ever wait, or in which the test alone ends the stream. A
  // look returns as soon as its write is done, so the long wait costs nothing, and a busy machine
  // cannot make a write that is only slow look like a stall or run out the timeout.
  private static final StreamTimings PATIENT =
      new StreamTimings(Duration.ofMinutes(1), Duration.ofSeconds(10));
  private static final String OVERWORLD = "minecraft:overworld";

  /// A request for as many boxes of 2,112 chunks as it takes to fill the buffers of a connection.
  private static byte[] bigRequest(int boxes) {
    var list = new ArrayList<Snapshot.Area>();
    for (int i = 0; i < boxes; i++) {
      list.add(new Snapshot.Area(0, 0, 48, 44));
    }
    return new SnapshotStreamRequest(OVERWORLD, list).toBytes();
  }

  private static byte[] smallRequest() {
    return new SnapshotStreamRequest(
            OVERWORLD, List.of(new Snapshot.Area(0, 0, 2, 1), new Snapshot.Area(5, 0, 1, 1)))
        .toBytes();
  }

  /// Waits up to a minute for a condition. A busy machine can take most of that to read and write
  /// the boxes that fill a connection's buffers, and no test here measures how long one takes.
  private static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
    for (int i = 0; i < 3000 && !condition.getAsBoolean(); i++) {
      Thread.sleep(20);
    }
    return condition.getAsBoolean();
  }

  /// Sends a request on a socket of its own and gives the socket back with nothing read.
  private static Socket send(SyncServer server, byte[] body) throws IOException {
    var socket = new Socket(InetAddress.getLoopbackAddress(), server.address().getPort());
    // A small window makes the server's writes block after little data.
    socket.setReceiveBufferSize(4096);
    String head =
        "POST /v1/snapshot/stream HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
            + "Authorization: Bearer "
            + Fixtures.KEY
            + "\r\nContent-Length: "
            + body.length
            + "\r\n\r\n";
    OutputStream out = socket.getOutputStream();
    out.write(head.getBytes(StandardCharsets.UTF_8));
    out.write(body);
    out.flush();
    return socket;
  }

  private static String infoStatus(SyncServer server) throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.address().getPort() + "/v1/info"))
            .header("Authorization", "Bearer " + Fixtures.KEY)
            .GET()
            .build();
    return Integer.toString(
        HttpClient.newHttpClient()
            .send(request, HttpResponse.BodyHandlers.ofString())
            .statusCode());
  }

  @Test
  void theAnswerIsA200OfChunkedLinesWithTheTypeOfLinesAndNoLength() throws Exception {
    var game = new FakeGame().full(OVERWORLD, -3, -3, 9, 9);
    var trace = Collections.synchronizedList(new ArrayList<String>());
    try (SyncServer server = SyncServer.start(game, Fixtures.config(), PATIENT, trace::add);
        Socket socket = send(server, smallRequest())) {
      socket.setSoTimeout(10_000);

      String raw = new String(readAll(socket.getInputStream()), StandardCharsets.ISO_8859_1);

      String head = raw.substring(0, raw.indexOf("\r\n\r\n")).toLowerCase(Locale.ROOT);
      assertTrue(head.startsWith("http/1.1 200"), head);
      assertTrue(head.contains("content-type: application/x-ndjson"), head);
      assertTrue(head.contains("transfer-encoding: chunked"), head);
      assertFalse(head.contains("content-length"), head);
      String body = dechunked(raw.substring(raw.indexOf("\r\n\r\n") + 4));
      List<String> lines = List.of(body.split("\n", -1));
      assertEquals(
          4, lines.size(), "two frames, the end frame and the empty rest after the last line feed");
      assertEquals("", lines.get(3));
      assertEquals("{\"end\":{\"frames\":2,\"outcome\":\"complete\"}}", lines.get(2));
      assertEquals(
          List.of("status 200", "read 1", "write 1", "read 2", "write 2", "end complete"), trace);
    }
  }

  @Test
  void aRefusalIsAnOrdinaryAnswerWithItsLengthAndNeverAStream() throws Exception {
    var game = new FakeGame();
    try (SyncServer server = SyncServer.start(game, Fixtures.config())) {
      var request =
          HttpRequest.newBuilder(
                  URI.create(
                      "http://127.0.0.1:" + server.address().getPort() + "/v1/snapshot/stream"))
              .header("Authorization", "Bearer " + Fixtures.KEY)
              .POST(HttpRequest.BodyPublishers.ofString("{\"boxes\":[],\"dimension\":\"x:y\"}"))
              .build();

      HttpResponse<String> response =
          HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

      assertEquals(400, response.statusCode());
      assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(""));
      assertTrue(response.headers().firstValue("Content-Length").isPresent());
    }
  }

  @Test
  void aClientThatStopsReadingIsLeftAfterTheTimeoutAndTheModStillAnswersOtherRequests()
      throws Exception {
    var game = new FakeGame().full(OVERWORLD, -3, -3, 60, 50);
    var trace = Collections.synchronizedList(new ArrayList<String>());
    try (SyncServer server = SyncServer.start(game, Fixtures.config(), QUICK, trace::add);
        Socket stalled = send(server, bigRequest(60))) {
      // The socket stays open and unread.
      assertFalse(stalled.isClosed());

      assertTrue(waitFor(() -> trace.contains("timed out")), trace.toString());

      assertEquals("200", infoStatus(server));
      int timedOutAt = trace.indexOf("timed out");
      assertEquals(timedOutAt + 1, trace.size(), "nothing happens after the mod gives up");
      // A slice that is slow rather than stuck traces a stall too, so the stall that the timeout
      // ends is the first of the last run of them.
      int stalledAt = timedOutAt - 1;
      while (trace.get(stalledAt - 1).equals("stalled")) {
        stalledAt--;
      }
      assertEquals("stalled", trace.get(stalledAt));
      assertEquals("read ", trace.get(stalledAt - 1).substring(0, 5), "the box it holds was read");
      assertFalse(trace.contains("end complete") || trace.contains("end failed"));
    }
  }

  @Test
  void aClientThatClosesTheConnectionEndsTheStreamWithoutAnEndFrameOrAnotherBox() throws Exception {
    var game = new FakeGame().full(OVERWORLD, -3, -3, 60, 50);
    var trace = Collections.synchronizedList(new ArrayList<String>());
    // The mod must not give up on the stalled write before the test closes the connection.
    try (SyncServer server = SyncServer.start(game, Fixtures.config(), PATIENT, trace::add)) {
      Socket socket = send(server, bigRequest(60));
      assertTrue(waitFor(() -> trace.contains("write 1")), trace.toString());

      socket.setSoLinger(true, 0);
      socket.close();

      assertTrue(waitFor(() -> trace.contains("closed") || trace.contains("timed out")));
      assertEquals("closed", trace.get(trace.size() - 1), trace.toString());
      assertFalse(trace.contains("end complete") || trace.contains("end failed"));
      assertEquals("200", infoStatus(server));
    }
  }

  @Test
  void aServerThatBeginsToStopBetweenBoxesTellsTheClientSoInAnEndFrame() throws Exception {
    var running = new AtomicReference<SyncServer>();
    var game =
        new FakeGame()
            .full(OVERWORLD, -3, -3, 9, 9)
            .whenChunkIsRead(
                1,
                () -> {
                  // The server begins to stop in the middle of the first box, from another thread
                  // because it waits for the stream to end. It starts late, so that this task
                  // reaches the wait before the flag is set and the wait, not the scheduler, is
                  // what holds the task until it is. The wait allows 10 s and the grace of the
                  // stop begins at close(), so the pause costs the stream none of it.
                  new Thread(
                          () -> {
                            pauseBeforeStopping();
                            running.get().close();
                          })
                      .start();
                  awaitStopping(running.get());
                });
    var trace = Collections.synchronizedList(new ArrayList<String>());
    SyncServer server = SyncServer.start(game, Fixtures.config(), PATIENT, trace::add);
    running.set(server);
    try (Socket socket = send(server, smallRequest())) {
      socket.setSoTimeout(10_000);

      String raw = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);

      List<String> lines =
          List.of(dechunked(raw.substring(raw.indexOf("\r\n\r\n") + 4)).split("\n", -1));
      assertEquals(3, lines.size(), "a frame, the end frame and the rest after the last line feed");
      assertTrue(lines.get(0).contains("\"status\":\"ok\""));
      assertTrue(lines.get(1).contains("\"code\":\"stopped\""), lines.get(1));
      assertTrue(lines.get(1).contains("\"frames\":1"), lines.get(1));
      assertEquals(List.of("status 200", "read 1", "write 1", "end failed"), trace);
    } finally {
      server.close();
    }
  }

  private static void pauseBeforeStopping() {
    try {
      Thread.sleep(200);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /// Waits until the thread that began to stop the server has set the flag the stream looks at.
  private static void awaitStopping(SyncServer server) {
    try {
      assertTrue(waitFor(server::isStopping), "the server began to stop");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /// A connection on which the first write never returns: it writes until the buffers of a client
  /// that does not read are full, then blocks as a write to such a client does, and the interrupt
  /// that ends it closes the channel as it does in the mod. Waiting for the trace to say "stalled"
  /// is not enough to know the write is stuck, because one slow look says it too, and a write that
  /// then finishes lets a server that is stopping end the stream with an end frame.
  private static final class Flooding extends FilterOutputStream {
    private final CountDownLatch flooding;

    Flooding(OutputStream connection, CountDownLatch flooding) {
      super(connection);
      this.flooding = flooding;
    }

    @Override
    public void write(byte[] bytes, int from, int length) throws IOException {
      flooding.countDown();
      byte[] filler = new byte[1 << 20];
      while (true) {
        out.write(filler, 0, filler.length);
      }
    }
  }

  /// Reads until the server ends the connection, by closing it or resetting it, and fails with a
  /// timeout if it never does.
  private static void awaitEndOfConnection(Socket socket) throws IOException {
    byte[] buffer = new byte[8192];
    try {
      InputStream in = socket.getInputStream();
      while (in.read(buffer) >= 0) {
        // The bytes are of no interest, only that they stop.
      }
    } catch (SocketException reset) {
      // A server that closes a connection that holds unread bytes resets it.
    }
  }

  @Test
  void aServerThatStopsWhileTheModWaitsToWriteClosesTheConnectionWithoutAnEndFrame()
      throws Exception {
    var game = new FakeGame().full(OVERWORLD, -3, -3, 9, 9);
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var flooding = new CountDownLatch(1);
    var slow = new StreamTimings(Duration.ofSeconds(60), Duration.ofMillis(20));
    SyncServer server =
        SyncServer.start(
            game, Fixtures.config(), slow, trace::add, out -> new Flooding(out, flooding));
    try (Socket stalled = send(server, smallRequest())) {
      stalled.setSoTimeout(10_000);
      assertFalse(stalled.isClosed());
      // From here the write cannot finish, however late the first look comes.
      assertTrue(flooding.await(10, TimeUnit.SECONDS), trace.toString());
      assertTrue(waitFor(() -> trace.contains("stalled")), trace.toString());

      server.close();

      assertTrue(waitFor(() -> trace.contains("server stopped")), trace.toString());
      assertFalse(trace.contains("timed out"));
      assertFalse(trace.contains("end complete") || trace.contains("end failed"));
      awaitEndOfConnection(stalled);
    } finally {
      server.close();
    }
  }

  private static byte[] readAll(InputStream in) throws IOException {
    return in.readAllBytes();
  }

  /// The body of a chunked answer: each chunk is its size in hexadecimal, a line end, the bytes and
  /// a line end, and a chunk of size zero ends the body.
  private static String dechunked(String chunked) {
    var body = new StringBuilder();
    int at = 0;
    while (true) {
      int lineEnd = chunked.indexOf("\r\n", at);
      int size = Integer.parseInt(chunked.substring(at, lineEnd).strip(), 16);
      if (size == 0) {
        return body.toString();
      }
      body.append(chunked, lineEnd + 2, lineEnd + 2 + size);
      at = lineEnd + 2 + size + 2;
    }
  }
}
