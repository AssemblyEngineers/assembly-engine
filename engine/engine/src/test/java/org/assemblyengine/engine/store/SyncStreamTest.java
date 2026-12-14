package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/// Pins what a stream of lines gives a reader that the fetches do not show: that the mod is made to
/// wait for a reader that has taken no line, that closing the stream closes the connection, and
/// that bytes cut off in the middle of a line are told from a body that ended after a line.
class SyncStreamTest {
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";
  private static final Duration LONG = Duration.ofSeconds(30);
  private static final int LINES = 64;

  @Test
  void aReaderThatTakesNoLineKeepsTheModWaiting() throws Exception {
    var written = new AtomicInteger();
    HttpServer server =
        server(exchange -> {
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            for (int i = 0; i < LINES; i++) {
              out.write(megabyteLine());
              out.flush();
              written.incrementAndGet();
            }
          } catch (IOException _) {
            // The reader closed the connection.
          }
        });
    try (SyncStream stream = open(server)) {
      assertInstanceOf(SyncStream.Line.class, stream.next());

      // Given time to write all of it, the mod has written only what the reader and the sockets
      // hold, which is far less than the whole.
      TimeUnit.MILLISECONDS.sleep(2_000);

      assertTrue(written.get() < LINES / 2, "the mod wrote " + written.get() + " lines");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void closingTheStreamClosesTheConnectionSoTheModFindsItsWriteFail() throws Exception {
    var failed = new AtomicBoolean();
    var ended = new CountDownLatch(1);
    HttpServer server =
        server(exchange -> {
          exchange.sendResponseHeaders(200, 0);
          OutputStream out = exchange.getResponseBody();
          try {
            for (int i = 0; i < 200; i++) {
              out.write(megabyteLine());
              out.flush();
            }
          } catch (IOException _) {
            failed.set(true);
          } finally {
            ended.countDown();
          }
        });
    try {
      SyncStream stream = open(server);
      assertInstanceOf(SyncStream.Line.class, stream.next());

      stream.close();

      assertTrue(ended.await(5, TimeUnit.SECONDS), "the mod went on writing");
      assertTrue(failed.get());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void aBodyThatEndsInTheMiddleOfALineGivesACutAndNotTheLine() throws Exception {
    HttpServer server =
        server(exchange -> {
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write("one\ntwo".getBytes(StandardCharsets.UTF_8));
          }
        });
    try (SyncStream stream = open(server)) {
      var first = assertInstanceOf(SyncStream.Line.class, stream.next());

      assertEquals("one", new String(first.bytes(), StandardCharsets.UTF_8));
      assertEquals(SyncStream.End.CUT, stream.next());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void aBodyThatEndsAfterALineFeedGivesClosed() throws Exception {
    HttpServer server =
        server(exchange -> {
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write("one\n".getBytes(StandardCharsets.UTF_8));
          }
        });
    try (SyncStream stream = open(server)) {
      assertInstanceOf(SyncStream.Line.class, stream.next());

      assertEquals(SyncStream.End.CLOSED, stream.next());
    } finally {
      server.stop(0);
    }
  }

  // ---- helpers

  /// What a test mod does with a request.
  private interface Handler {
    void handle(HttpExchange exchange) throws IOException;
  }

  private static HttpServer server(Handler handler) throws IOException {
    var address = new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0);
    HttpServer server = HttpServer.create(address, 0);
    server.createContext(
        "/",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          handler.handle(exchange);
        });
    server.start();
    return server;
  }

  private static SyncStream open(HttpServer server) throws Exception {
    var mod = new Servers.Server(server.getAddress().getPort(), KEY, false, List.of());
    return SyncStream.open(mod, "/v1/snapshot/stream", "{}".getBytes(StandardCharsets.UTF_8), LONG)
        .orElseThrow();
  }

  /// A line of one mebibyte, which is more than the sockets between a mod and a reader hold.
  private static byte[] megabyteLine() {
    byte[] line = new byte[1 << 20];
    Arrays.fill(line, (byte) 'a');
    line[line.length - 1] = '\n';
    return line;
  }
}
