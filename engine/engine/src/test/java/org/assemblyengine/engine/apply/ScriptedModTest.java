package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.Fingerprint;
import org.junit.jupiter.api.Test;

/// Pins the engine test mod's routing, reply, evidence, fingerprint, and observer behavior.
class ScriptedModTest {
  @Test
  void routesByMethodAndRawPathWhileLoggingQueriesAndAuthorization() throws IOException {
    try (var mod = new ScriptedMod()) {
      mod.on(
          "GET /v1/items%2Fcurrent",
          new ScriptedMod.Reply(200, "first"), new ScriptedMod.Reply(201, "last"));
      mod.on("POST /v1/items%2Fcurrent", new ScriptedMod.Reply(202, "post"));
      mod.on("GET /v1/items%2Fcurrent/other", new ScriptedMod.Reply(203, "unrelated"));

      var unrelated = request(mod, "GET", "/v1/items%2Fcurrent/other", new byte[0]);
      var first = request(mod, "GET", "/v1/items%2Fcurrent?limit=1", new byte[0]);
      var second = request(mod, "GET", "/v1/items%2Fcurrent?limit=2", new byte[0]);
      var repeated = request(mod, "GET", "/v1/items%2Fcurrent?limit=3", new byte[0]);
      var differentMethod = request(mod, "POST", "/v1/items%2Fcurrent", new byte[0]);

      assertEquals(
          List.of("unrelated", "first", "last", "last", "post"),
          List.of(
              unrelated.body(),
              first.body(),
              second.body(),
              repeated.body(),
              differentMethod.body()));
      assertEquals(
          List.of(203, 200, 201, 201, 202),
          List.of(
              unrelated.status(),
              first.status(),
              second.status(),
              repeated.status(),
              differentMethod.status()));
      assertEquals(
          List.of(
              "GET /v1/items%2Fcurrent/other test-key",
              "GET /v1/items%2Fcurrent?limit=1 test-key",
              "GET /v1/items%2Fcurrent?limit=2 test-key",
              "GET /v1/items%2Fcurrent?limit=3 test-key",
              "POST /v1/items%2Fcurrent test-key"),
          mod.requests());
    }
  }

  @Test
  void recordsPostAndPutBytesAndEchoesOnlyAnUnscriptedPut() throws IOException {
    try (var mod = new ScriptedMod()) {
      byte[] posted = {0, 1, (byte) 0xff};
      byte[] latestPosted = {4, 5, (byte) 0xfd};
      byte[] put = "protection list\n".getBytes(StandardCharsets.UTF_8);
      byte[] binaryPut = {3, 2, (byte) 0xfe};

      mod.on("POST /v1/submit", new ScriptedMod.Reply(200, ScriptedMod.LAST_POSTED));
      mod.on("PUT /v1/scripted", new ScriptedMod.Reply(202, "accepted"));
      mod.on("GET /v1/latest", new ScriptedMod.Reply(201, ScriptedMod.LAST_POSTED));

      var postReply = request(mod, "POST", "/v1/submit", posted);
      var putReply = request(mod, "PUT", "/v1/protection", put);
      var latestPostReply = request(mod, "POST", "/v1/submit", latestPosted);
      var scriptedPut = request(mod, "PUT", "/v1/scripted", binaryPut);
      var latestReply = request(mod, "GET", "/v1/latest", new byte[0]);
      var missing = request(mod, "GET", "/v1/missing", new byte[0]);

      assertEquals(Fingerprint.of(posted).text(), postReply.body());
      assertEquals(Fingerprint.of(latestPosted).text(), latestPostReply.body());
      assertEquals(200, postReply.status());
      assertEquals(200, latestPostReply.status());
      assertEquals("protection list\n", putReply.body());
      assertEquals(200, putReply.status());
      assertEquals(202, scriptedPut.status());
      assertEquals("accepted", scriptedPut.body());
      assertEquals(201, latestReply.status());
      assertEquals(Fingerprint.of(latestPosted).text(), latestReply.body());
      assertEquals(404, missing.status());
      assertEquals("", missing.body());
      assertArrayEquals(posted, mod.posted().getFirst());
      assertArrayEquals(latestPosted, mod.posted().get(1));
      assertArrayEquals(put, mod.puts().getFirst());
      assertArrayEquals(binaryPut, mod.puts().get(1));
    }
  }

  @Test
  void observerRunsBeforeEachResponseIsReceived() throws Exception {
    var events = new CopyOnWriteArrayList<String>();
    var hookEntered = new CountDownLatch(1);
    var releaseHook = new CountDownLatch(1);
    var responseComplete = new CountDownLatch(1);

    try (var mod = new ScriptedMod()) {
      mod.on("GET /v1/info", new ScriptedMod.Reply(200, "ok"))
          .observing(target -> {
            events.add("observed " + target);
            hookEntered.countDown();
            await(releaseHook);
          });

      try (var executor = Executors.newSingleThreadExecutor()) {
        var response =
            executor.submit(() -> {
              var received = request(mod, "GET", "/v1/info?first", new byte[0]);
              events.add("response first");
              responseComplete.countDown();
              return received;
            });

        assertTrue(hookEntered.await(5, TimeUnit.SECONDS));
        assertFalse(responseComplete.await(2, TimeUnit.SECONDS));

        releaseHook.countDown();

        assertEquals("ok", response.get(5, TimeUnit.SECONDS).body());
      } finally {
        releaseHook.countDown();
      }

      request(mod, "GET", "/v1/info?second", new byte[0]);
      events.add("response second");

      assertEquals(
          List.of(
              "observed GET /v1/info?first",
              "response first",
              "observed GET /v1/info?second",
              "response second"),
          events);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new AssertionError("timed out waiting for the observer release");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted while waiting for the observer release", exception);
    }
  }

  private static Response request(ScriptedMod mod, String method, String target, byte[] body)
      throws IOException {
    var connection =
        (HttpURLConnection)
            URI.create("http://127.0.0.1:" + mod.port() + target).toURL().openConnection();
    connection.setRequestMethod(method);
    connection.setRequestProperty("Authorization", "test-key");

    if (!method.equals("GET")) {
      connection.setDoOutput(true);
      try (var output = connection.getOutputStream()) {
        output.write(body);
      }
    }

    int status = connection.getResponseCode();
    var input = status < 400 ? connection.getInputStream() : connection.getErrorStream();
    byte[] response;
    if (input == null) {
      response = new byte[0];
    } else {
      try (input) {
        response = input.readAllBytes();
      }
    }
    connection.disconnect();

    return new Response(status, new String(response, StandardCharsets.UTF_8));
  }

  /// Holds an HTTP response's status and UTF-8 body.
  private record Response(int status, String body) {}
}
