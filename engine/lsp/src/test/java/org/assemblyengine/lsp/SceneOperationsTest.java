package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A scene request keeps the view captured before its asynchronous work starts.
class SceneOperationsTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  @TempDir Path site;

  private void copy(String path) throws Exception {
    Path target = site.resolve(path);
    Files.createDirectories(target.getParent());
    Files.copy(FIXTURE.resolve(path), target);
  }

  private static JsonValue json(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static JsonObject response(
      LspTransport client, java.util.concurrent.ExecutorService threads, int id) throws Exception {
    for (int count = 0; count < 100; count++) {
      var message = threads.submit(client::read).get(10, TimeUnit.SECONDS).orElseThrow();
      var value = (JsonObject) ((ReadResult.Accepted) message.body()).value();
      if (value.members().containsKey("id")) {
        assertEquals(new JsonInteger(id), value.members().get("id"));
        return value;
      }
    }
    throw new AssertionError("response missing: " + id);
  }

  @Test
  void ordinarySessionKeepsSceneMethodsUnknownWhileResynchronizing() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var sessionThreads = Executors.newFixedThreadPool(2);
    try (var input = new PipedInputStream();
        var clientOutput = new PipedOutputStream(input);
        var clientInput = new PipedInputStream();
        var output = new PipedOutputStream(clientInput);
        var operations =
            new EditorOperations(
                EditorContext.start(EditorWorkspaceTest.BOTH),
                new Workspace.Threads(timer, workers))) {
      var server = sessionThreads.submit(() -> new LspSession(input, output, operations).run());
      var client = new LspTransport(clientInput, clientOutput);
      client.write(
          json(
              "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                  + site.toUri()
                  + "\"}}"));
      response(client, sessionThreads, 1);
      client.write(json("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}"));
      client.write(json("{\"id\":2,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}"));
      response(client, sessionThreads, 2);
      client.write(
          json(
              "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
                  + site.resolve("floor.ae").toUri()
                  + "\",\"languageId\":\"ae\",\"version\":1,\"text\":\"invalid {\"}}}"));
      client.writeFrame("{".getBytes(StandardCharsets.UTF_8));
      JsonObject parse;
      do {
        var message = sessionThreads.submit(client::read).get(10, TimeUnit.SECONDS).orElseThrow();
        parse = (JsonObject) ((ReadResult.Accepted) message.body()).value();
      } while (!parse.members().containsKey("id"));
      assertEquals(JsonRpc.error(JsonNull.NULL, -32700, "Parse error"), parse);
      client.write(json("{\"id\":3,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/designCells\"}"));
      client.write(json("{\"id\":4,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/tiles\"}"));
      assertEquals(
          JsonRpc.error(new JsonInteger(3), -32601, "Method not found"),
          response(client, sessionThreads, 3));
      assertEquals(
          JsonRpc.error(new JsonInteger(4), -32601, "Method not found"),
          response(client, sessionThreads, 4));
      client.write(json("{\"id\":5,\"jsonrpc\":\"2.0\",\"method\":\"shutdown\"}"));
      assertEquals(
          JsonRpc.result(new JsonInteger(5), JsonNull.NULL), response(client, sessionThreads, 5));
      client.write(json("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      assertEquals(0, server.get(10, TimeUnit.SECONDS));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      sessionThreads.shutdownNow();
    }
  }

  @Test
  void cancellingATakenSceneRequestAnswersOnce() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var sessionThreads = Executors.newFixedThreadPool(2);
    var release = new CountDownLatch(1);
    var occupied = new CountDownLatch(2);
    Runnable hold =
        () -> {
          occupied.countDown();
          try {
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        };
    var clientInput = new PipedInputStream();
    var output = new PipedOutputStream(clientInput);
    try (var input = new PipedInputStream();
        var clientOutput = new PipedOutputStream(input);
        clientInput;
        var operations =
            new EditorOperations(
                EditorContext.start(EditorWorkspaceTest.BOTH),
                new Workspace.Threads(timer, workers),
                CompileReports.NONE,
                EditorOperations.Mode.SERVE)) {
      var sceneAnswer = new CompletableFuture<CompletableFuture<LspSession.Reply>>();
      var watched =
          new LspSession.Operations() {
            @Override
            public void initialize(Initialize.Selection selection, LspSession.Output out)
                throws java.io.IOException {
              operations.initialize(selection, out);
            }

            @Override
            public void initialized() throws java.io.IOException {
              operations.initialized();
            }

            @Override
            public void notification(LspSession.Call call) throws java.io.IOException {
              operations.notification(call);
            }

            @Override
            public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call)
                throws java.io.IOException {
              var answer = operations.request(call);
              if (call.method().equals("ae/scene/designCells"))
                sceneAnswer.complete(answer.orElseThrow());
              return answer;
            }

            @Override
            public void resynchronize() throws java.io.IOException {
              operations.resynchronize();
            }

            @Override
            public boolean resynchronizing() {
              return operations.resynchronizing();
            }

            @Override
            public boolean acceptsSceneRequests() {
              return operations.acceptsSceneRequests();
            }
          };
      var server = sessionThreads.submit(() -> new LspSession(input, output, watched).run());
      var client = new LspTransport(clientInput, clientOutput);
      client.write(
          json(
              "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                  + site.toUri()
                  + "\"}}"));
      response(client, sessionThreads, 1);
      client.write(json("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}"));
      client.write(json("{\"id\":2,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}"));
      response(client, sessionThreads, 2);
      workers.execute(hold);
      workers.execute(hold);
      assertTrue(occupied.await(10, TimeUnit.SECONDS));
      client.write(
          json(
              "{\"id\":7,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"region\":{\"min\":[0,0,0],\"max\":[15,15,15]}}}"));
      client.write(json("{\"id\":8,\"jsonrpc\":\"2.0\",\"method\":\"unknown\"}"));
      var marker = response(client, sessionThreads, 8);
      assertEquals(JsonRpc.error(new JsonInteger(8), -32601, "Method not found"), marker);
      client.write(
          json("{\"jsonrpc\":\"2.0\",\"method\":\"$/cancelRequest\",\"params\":{\"id\":7}}"));
      var cancelled = response(client, sessionThreads, 7);
      assertEquals(JsonRpc.error(new JsonInteger(7), -32800, "Request cancelled"), cancelled);
      release.countDown();
      sceneAnswer.get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS);
      client.write(json("{\"id\":9,\"jsonrpc\":\"2.0\",\"method\":\"shutdown\"}"));
      var shutdown = response(client, sessionThreads, 9);
      assertEquals(JsonRpc.result(new JsonInteger(9), JsonNull.NULL), shutdown);
      client.write(json("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      assertEquals(0, server.get(10, TimeUnit.SECONDS));
      output.close();
      assertTrue(sessionThreads.submit(client::read).get(10, TimeUnit.SECONDS).isEmpty());
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      sessionThreads.shutdownNow();
      output.close();
    }
  }

  @Test
  void laterChangeDoesNotReplaceACapturedView() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var release = new CountDownLatch(1);
    var occupied = new CountDownLatch(2);
    try (var operations =
        new EditorOperations(
            EditorContext.start(EditorWorkspaceTest.BOTH),
            new Workspace.Threads(timer, workers),
            CompileReports.NONE,
            EditorOperations.Mode.SERVE)) {
      operations.initialize(
          new Initialize.Selection(
              site, SourcePositions.Encoding.UTF16, EditorWorkspaceTest.PLAIN_CLIENT),
          _ -> {});
      operations.initialized();
      var elements =
          (LspSession.Success)
              operations
                  .request(new LspSession.Call("ae/elements", Optional.empty()))
                  .orElseThrow()
                  .get(10, TimeUnit.SECONDS);
      JsonValue identity = ((JsonObject) elements.value()).members().get("snapshot");
      Runnable hold =
          () -> {
            occupied.countDown();
            try {
              release.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          };
      workers.execute(hold);
      workers.execute(hold);
      assertTrue(occupied.await(10, TimeUnit.SECONDS));
      var params =
          new JsonObject(
              java.util.Map.of(
                  "compile", identity, "region", json("{\"min\":[0,0,0],\"max\":[15,15,15]}")));
      var request =
          operations
              .request(new LspSession.Call("ae/scene/designCells", Optional.of(params)))
              .orElseThrow();
      var change =
          json(
              "{\"textDocument\":{\"uri\":\""
                  + site.resolve("floor.ae").toUri()
                  + "\",\"version\":6},\"contentChanges\":[{\"text\":\"invalid {\"}]}");
      operations.notification(
          new LspSession.Call(
              "textDocument/didOpen",
              Optional.of(
                  json(
                      "{\"textDocument\":{\"uri\":\""
                          + site.resolve("floor.ae").toUri()
                          + "\",\"languageId\":\"ae\",\"version\":5,\"text\":\"invalid {\"}}"))));
      operations.notification(new LspSession.Call("textDocument/didChange", Optional.of(change)));
      release.countDown();
      var answer = (LspSession.Success) request.get(10, TimeUnit.SECONDS);
      assertEquals(JsonBoolean.FALSE, ((JsonObject) answer.value()).members().get("stale"));
      assertEquals(identity, ((JsonObject) answer.value()).members().get("compile"));
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
    }
  }
}
