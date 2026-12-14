package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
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
  private static final int SCENE_WORKERS = 2;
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

  private static JsonObject response(LspTransport client, ExecutorService threads, int id)
      throws Exception {
    for (int count = 0; count < 100; count++) {
      var message = threads.submit(client::read).get(10, TimeUnit.SECONDS).orElseThrow();
      var value = (JsonObject) ((ReadResult.Accepted) message.body()).value();
      if (value.members().containsKey("id")) {
        assertEquals(new JsonInteger(id), value.members().get("id"), value::toString);
        return value;
      }
    }
    throw new AssertionError("response missing: " + id);
  }

  @Test
  void ordinarySessionKeepsSceneMethodsUnknownWhileResynchronizing() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newFixedThreadPool(SCENE_WORKERS);
        var operations =
            new EditorOperations(
                EditorContext.start(EditorWorkspaceTest.BOTH),
                new Workspace.Threads(timer, workers));
        var sessionThreads = Executors.newFixedThreadPool(2);
        var input = new PipedInputStream();
        var clientOutput = new PipedOutputStream(input);
        var clientInput = new PipedInputStream();
        var output = new PipedOutputStream(clientInput)) {
      var server = sessionThreads.submit(() -> new LspSession(input, output, operations).run());
      var client = new LspTransport(clientInput, clientOutput);
      initialize(client, sessionThreads);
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
      finish(client, sessionThreads, server, 5);
    }
  }

  @Test
  void cancellingATakenSceneRequestAnswersOnce() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newFixedThreadPool(SCENE_WORKERS);
        var operations = serveOperations(timer, workers);
        var sessionThreads = Executors.newFixedThreadPool(2);
        var input = new PipedInputStream();
        var clientOutput = new PipedOutputStream(input);
        var clientInput = new PipedInputStream()) {
      var client = new LspTransport(clientInput, clientOutput);
      try (var output = new PipedOutputStream(clientInput)) {
        var watched = new SceneReplyWatch(operations);
        var server = sessionThreads.submit(() -> new LspSession(input, output, watched).run());
        initialize(client, sessionThreads);
        try (var gate = new SceneWorkerGate(workers)) {
          gate.awaitOccupied();
          cancelTakenRequest(client, sessionThreads);
        }
        // Drain the scene task and its reply callback before shutdown can hide a second answer.
        watched.awaitCompletion();
        workers.shutdown();
        assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS), "scene work did not finish");
        finish(client, sessionThreads, server, 9);
      }
      assertTrue(
          sessionThreads.submit(client::read).get(10, TimeUnit.SECONDS).isEmpty(),
          "messages remained after the scene and shutdown responses");
    }
  }

  private static void cancelTakenRequest(LspTransport client, ExecutorService sessionThreads)
      throws Exception {
    client.write(
        json(
            "{\"id\":7,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"region\":{\"min\":[0,0,0],\"max\":[15,15,15]}}}"));
    // The later request proves the session reader has dispatched the scene request.
    client.write(json("{\"id\":8,\"jsonrpc\":\"2.0\",\"method\":\"unknown\"}"));
    assertEquals(
        JsonRpc.error(new JsonInteger(8), -32601, "Method not found"),
        response(client, sessionThreads, 8));
    client.write(
        json("{\"jsonrpc\":\"2.0\",\"method\":\"$/cancelRequest\",\"params\":{\"id\":7}}"));
    assertEquals(
        JsonRpc.error(new JsonInteger(7), -32800, "Request cancelled"),
        response(client, sessionThreads, 7));
  }

  private void initialize(LspTransport client, ExecutorService sessionThreads) throws Exception {
    client.write(
        json(
            "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                + site.toUri()
                + "\"}}"));
    response(client, sessionThreads, 1);
    client.write(json("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}"));
    client.write(json("{\"id\":2,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}"));
    response(client, sessionThreads, 2);
  }

  private static void finish(
      LspTransport client, ExecutorService threads, Future<Integer> server, int id)
      throws Exception {
    client.write(json("{\"id\":" + id + ",\"jsonrpc\":\"2.0\",\"method\":\"shutdown\"}"));
    assertEquals(JsonRpc.result(new JsonInteger(id), JsonNull.NULL), response(client, threads, id));
    client.write(json("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
    assertEquals(0, server.get(10, TimeUnit.SECONDS));
  }

  private static EditorOperations serveOperations(
      ScheduledExecutorService timer, ExecutorService workers) {
    return new EditorOperations(
        EditorContext.start(EditorWorkspaceTest.BOTH),
        new Workspace.Threads(timer, workers),
        CompileReports.NONE,
        EditorOperations.Mode.SERVE);
  }

  /// Observes the actual scene future while leaving dispatch and cancellation with the session.
  private static final class SceneReplyWatch implements LspSession.Operations {
    private final EditorOperations delegate;
    private volatile CompletableFuture<LspSession.Reply> scene;

    SceneReplyWatch(EditorOperations delegate) {
      this.delegate = delegate;
    }

    void awaitCompletion() throws Exception {
      var taken = scene;
      assertNotNull(taken, "the session did not take the scene request");
      taken.get(10, TimeUnit.SECONDS);
    }

    @Override
    public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call)
        throws IOException {
      var answer = delegate.request(call);
      if (call.method().equals("ae/scene/designCells")) scene = answer.orElseThrow();
      return answer;
    }

    @Override
    public void initialize(Initialize.Selection selection, LspSession.Output out)
        throws IOException {
      delegate.initialize(selection, out);
    }

    @Override
    public void initialized() throws IOException {
      delegate.initialized();
    }

    @Override
    public void notification(LspSession.Call call) throws IOException {
      delegate.notification(call);
    }

    @Override
    public void resynchronize() throws IOException {
      delegate.resynchronize();
    }

    @Override
    public boolean resynchronizing() {
      return delegate.resynchronizing();
    }

    @Override
    public boolean acceptsSceneRequests() {
      return delegate.acceptsSceneRequests();
    }
  }

  /// Holds every worker so the scene request can capture its view before its work runs.
  private static final class SceneWorkerGate implements AutoCloseable {
    private final CountDownLatch occupied = new CountDownLatch(SCENE_WORKERS);
    private final CountDownLatch release = new CountDownLatch(1);

    SceneWorkerGate(ExecutorService workers) {
      for (int index = 0; index < SCENE_WORKERS; index++) workers.execute(this::hold);
    }

    private void hold() {
      occupied.countDown();
      try {
        release.await();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }

    void awaitOccupied() throws InterruptedException {
      assertTrue(occupied.await(10, TimeUnit.SECONDS), "scene workers did not reach their gate");
    }

    @Override
    public void close() {
      release.countDown();
    }
  }

  @Test
  void laterChangeDoesNotReplaceACapturedView() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newFixedThreadPool(SCENE_WORKERS);
        var operations = serveOperations(timer, workers)) {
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
      CompletableFuture<LspSession.Reply> request;
      try (var gate = new SceneWorkerGate(workers)) {
        gate.awaitOccupied();
        var params =
            new JsonObject(
                Map.of(
                    "compile", identity, "region", json("{\"min\":[0,0,0],\"max\":[15,15,15]}")));
        request =
            operations
                .request(new LspSession.Call("ae/scene/designCells", Optional.of(params)))
                .orElseThrow();
        changeFloor(operations);
      }
      var answer = (LspSession.Success) request.get(10, TimeUnit.SECONDS);
      assertEquals(JsonBoolean.FALSE, ((JsonObject) answer.value()).members().get("stale"));
      assertEquals(identity, ((JsonObject) answer.value()).members().get("compile"));
    }
  }

  private void changeFloor(EditorOperations operations) throws IOException {
    var uri = site.resolve("floor.ae").toUri();
    var open =
        json(
            "{\"textDocument\":{\"uri\":\""
                + uri
                + "\",\"languageId\":\"ae\",\"version\":5,\"text\":\"invalid {\"}}");
    var change =
        json(
            "{\"textDocument\":{\"uri\":\""
                + uri
                + "\",\"version\":6},\"contentChanges\":[{\"text\":\"invalid {\"}]}");
    operations.notification(new LspSession.Call("textDocument/didOpen", Optional.of(open)));
    operations.notification(new LspSession.Call("textDocument/didChange", Optional.of(change)));
  }
}
