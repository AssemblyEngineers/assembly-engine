package org.assemblyengine.cli;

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
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.apply.ScriptedMod.ReplyPolicy;
import org.junit.jupiter.api.Test;

/// Pins the CLI conformance mod's routing, reply, PUT evidence, and one-shot hook behavior.
class ScriptedModTest {
  @Test
  void routesByMethodAndRawPathAndLogsQueriesAuthorizationAndPutText() throws IOException {
    try (var mod = new ScriptedMod(ReplyPolicy.LITERAL)) {
      mod.on(
          "GET /v1/items%2Fcurrent",
          new ScriptedMod.Reply(200, "first"), new ScriptedMod.Reply(201, "last"));
      mod.on("POST /v1/items%2Fcurrent", new ScriptedMod.Reply(202, "post"));
      mod.on("GET /v1/items%2Fcurrent/other", new ScriptedMod.Reply(203, "unrelated"));

      var unrelated = request(mod, "GET", "/v1/items%2Fcurrent/other", "");
      var first = request(mod, "GET", "/v1/items%2Fcurrent?limit=1", "");
      var second = request(mod, "GET", "/v1/items%2Fcurrent?limit=2", "");
      var repeated = request(mod, "GET", "/v1/items%2Fcurrent?limit=3", "");
      var differentMethod = request(mod, "POST", "/v1/items%2Fcurrent", "");
      var put = request(mod, "PUT", "/v1/protection", "protection list\n");
      var missing = request(mod, "GET", "/v1/missing", "");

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
      assertEquals(200, put.status());
      assertEquals("protection list\n", put.body());
      assertEquals(404, missing.status());
      assertEquals("", missing.body());
      assertEquals(List.of("protection list\n"), mod.putText());
      assertEquals(
          List.of(
              "GET /v1/items%2Fcurrent/other test-key",
              "GET /v1/items%2Fcurrent?limit=1 test-key",
              "GET /v1/items%2Fcurrent?limit=2 test-key",
              "GET /v1/items%2Fcurrent?limit=3 test-key",
              "POST /v1/items%2Fcurrent test-key",
              "PUT /v1/protection test-key",
              "GET /v1/missing test-key"),
          mod.requests());
    }
  }

  @Test
  void scriptedRepliesRemainLiteralAfterAPost() throws IOException {
    try (var mod = new ScriptedMod(ReplyPolicy.LITERAL)) {
      mod.on("GET /v1/result", new ScriptedMod.Reply(200, ScriptedMod.LAST_POSTED));

      request(mod, "POST", "/v1/submit", "posted");
      var result = request(mod, "GET", "/v1/result", "");

      assertEquals(ScriptedMod.LAST_POSTED, result.body());
    }
  }

  @Test
  void beforeHookRunsOnceBeforeTheResponseIsReceived() throws Exception {
    var events = new CopyOnWriteArrayList<String>();
    var hookEntered = new CountDownLatch(1);
    var releaseHook = new CountDownLatch(1);
    var responseComplete = new CountDownLatch(1);
    try (var mod = new ScriptedMod(ReplyPolicy.LITERAL)) {
      mod.on("GET /v1/transaction", new ScriptedMod.Reply(200, "ready"));
      mod.on("GET /v1/transaction/other", new ScriptedMod.Reply(200, "other"));
      mod.before(
          "GET /v1/transaction",
          () -> {
            events.add("hook");
            hookEntered.countDown();
            await(releaseHook);
          });

      try (var executor = Executors.newSingleThreadExecutor()) {
        var unrelated = executor.submit(() -> request(mod, "GET", "/v1/transaction/other", ""));
        assertEquals("other", unrelated.get(5, TimeUnit.SECONDS).body());
        assertEquals(List.of(), events);

        var response =
            executor.submit(() -> {
              var received = request(mod, "GET", "/v1/transaction?poll=1", "");
              events.add("response first");
              responseComplete.countDown();
              return received;
            });
        assertTrue(hookEntered.await(5, TimeUnit.SECONDS));
        assertFalse(responseComplete.await(2, TimeUnit.SECONDS));
        releaseHook.countDown();
        assertEquals("ready", response.get(5, TimeUnit.SECONDS).body());
      } finally {
        releaseHook.countDown();
      }
      request(mod, "GET", "/v1/transaction?poll=2", "");
      events.add("response second");

      assertEquals(List.of("hook", "response first", "response second"), events);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new AssertionError("timed out waiting for the hook release");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted while waiting for the hook release", exception);
    }
  }

  private static Response request(ScriptedMod mod, String method, String target, String body)
      throws IOException {
    var connection =
        (HttpURLConnection)
            URI.create("http://127.0.0.1:" + mod.port() + target).toURL().openConnection();
    connection.setRequestMethod(method);
    connection.setRequestProperty("Authorization", "test-key");
    if (!method.equals("GET")) {
      connection.setDoOutput(true);
      try (var output = connection.getOutputStream()) {
        output.write(body.getBytes(StandardCharsets.UTF_8));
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
