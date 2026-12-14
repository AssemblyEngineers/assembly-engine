package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Tests the client transcript through the front and a child that controls its own replies.
class RoutedResponseIntegrationTest {
  private static final int LIMIT = 512;
  private static final String QUERY = "ae/workspace/settings";

  @Test
  void responseLimitMeasuresBytesAndTheNextFrameStillAnswersItsRequest() throws Exception {
    try (var session = new Session()) {
      var clientId = new JsonString("request \", with a slash \\");
      String id = json(clientId);
      for (int size : List.of(LIMIT - 1, LIMIT, LIMIT + 1)) {
        JsonValue routedId = session.takeRequest(id);
        String padding = responsePadding(routedId, size);
        JsonObject response = response(routedId, padding);
        assertEquals(size, CanonicalJson.write(response).length);
        session.compile.channel().send(response);
        String expected =
            size > LIMIT
                ? "{\"error\":{\"code\":-32803,\"data\":{\"limit\":"
                    + LIMIT
                    + "},\"message\":\"Response too large\"},\"id\":"
                    + id
                    + ",\"jsonrpc\":\"2.0\"}"
                : json(response(clientId, padding));
        assertEquals(expected, session.read());
      }

      // Reusing the ID checks that the oversized reply settled it and left the pipe aligned.
      session.compile.channel().send(response(session.takeRequest(id), "after limit"));
      assertEquals(json(response(clientId, "after limit")), session.read());
      session.compile.exit();
      String stopped = session.read();
      assertTrue(stopped.contains("\"method\":\"ae/compile/stopped\""), stopped);
      session.finish(8);
    }
  }

  @Test
  void shutdownRefusesNewRequestsWhileADeliveryAlreadyTakenCanStillAnswer() throws Exception {
    try (var session = new Session()) {
      JsonValue handed = session.takeRequest("2");
      session.shutdown(3);
      session.send(request("4", QUERY));
      assertEquals(
          "{\"error\":{\"code\":-32600,\"message\":\"Invalid Request\"},\"id\":4,\"jsonrpc\":\"2.0\"}",
          session.read());

      session.compile.channel().send(response(handed, "already taken"));
      assertEquals(json(response(new JsonInteger(2), "already taken")), session.read());
      session.exitAfterShutdown();
    }
  }

  private static String responsePadding(JsonValue id, int bytes) {
    // Include a multibyte character so a character-count limit would accept the oversized frame.
    String prefix = "é";
    int remaining = bytes - CanonicalJson.write(response(id, prefix)).length;
    return prefix + "x".repeat(remaining);
  }

  private static JsonObject response(JsonValue id, String result) {
    return new JsonObject(
        Map.of("id", id, "jsonrpc", new JsonString("2.0"), "result", new JsonString(result)));
  }

  private static String request(String id, String method) {
    return "{\"id\":" + id + ",\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\"}";
  }

  private static String json(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  /// The small bound changes only the capacity. Requests and replies cross the normal pipes.
  private static final class Session implements AutoCloseable {
    private final TestProtocol protocol = new TestProtocol();
    private final TestPipe fromClient = new TestPipe();
    private final TestPipe toClient = new TestPipe();
    private final FakeChildren children = new FakeChildren();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final CompletableFuture<Integer> server;
    private final FakeChildren.FakeChild compile;

    Session() throws Exception {
      server = CompletableFuture.supplyAsync(this::serve, Front.OWN_THREAD);
      try {
        send(
            "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\","
                + "\"params\":{\"rootUri\":\"file:///site\"}}");
        String ready = read();
        assertTrue(ready.contains("\"result\""), ready);
        compile = children.last(Launcher.Role.COMPILE);
        assertInstanceOf(
            Delivery.Begin.class, Front.within(() -> compile.channel().take().orElseThrow()));
      } catch (Exception | AssertionError failure) {
        try {
          close();
        } catch (IOException cleanup) {
          failure.addSuppressed(cleanup);
        }
        throw failure;
      }
    }

    private int serve() {
      try (var output = toClient.output();
          var stderr = new PrintStream(errors)) {
        return ServeServer.run(
            new ServeServer.Streams(fromClient.input(), output, stderr), protocol, children, LIMIT);
      } catch (IOException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private void send(String body) throws IOException {
      protocol.write(fromClient.output(), body.getBytes(StandardCharsets.UTF_8));
    }

    private String read() throws Exception {
      var body = Front.within(() -> protocol.read(toClient.input()));
      assertTrue(body.isPresent(), errors::toString);
      return new String(body.orElseThrow(), StandardCharsets.UTF_8);
    }

    private JsonValue takeRequest(String clientId) throws Exception {
      send(request(clientId, QUERY));
      Delivery delivery = Front.within(() -> compile.channel().take().orElseThrow());
      var message = assertInstanceOf(Delivery.Message.class, delivery);
      var parsed = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(message.body()));
      var body = assertInstanceOf(JsonObject.class, parsed.value());
      assertEquals(new JsonString(QUERY), body.members().get("method"));
      return body.members().get("id");
    }

    private void shutdown(int id) throws Exception {
      send(request(Integer.toString(id), "shutdown"));
      assertEquals("{\"id\":" + id + ",\"jsonrpc\":\"2.0\",\"result\":null}", read());
    }

    private void finish(int id) throws Exception {
      shutdown(id);
      exitAfterShutdown();
    }

    private void exitAfterShutdown() throws Exception {
      send("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
      assertEquals(0, server.get(10, TimeUnit.SECONDS), errors::toString);
      assertTrue(protocol.read(toClient.input()).isEmpty(), "unexpected trailing client frame");
    }

    @Override
    public void close() throws IOException {
      fromClient.close();
      try {
        server.get(10, TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted waiting for the front", interrupted);
      } catch (ExecutionException | TimeoutException failure) {
        throw new IOException("front did not stop: " + errors, failure);
      } finally {
        children.of(Launcher.Role.COMPILE).forEach(FakeChildren.FakeChild::exit);
        toClient.close();
      }
    }
  }
}
