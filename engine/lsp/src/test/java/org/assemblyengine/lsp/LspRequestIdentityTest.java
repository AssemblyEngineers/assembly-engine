package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises request identity at session reader boundaries, where operation futures can settle.
class LspRequestIdentityTest {
  private static final JsonInteger ID = new JsonInteger(7);
  private static final JsonInteger SHUTDOWN_ID = new JsonInteger(8);
  private static final JsonString NEW_RESULT = new JsonString("new result");
  private static final JsonObject QUERY = request(ID, "ae/elements");
  private static final JsonObject CANCEL =
      JsonRpc.notification("$/cancelRequest", new JsonObject(Map.of("id", ID)));
  private static final JsonObject SHUTDOWN = request(SHUTDOWN_ID, "shutdown");
  private static final JsonObject EXIT = JsonRpc.notification("exit");
  private static final Initialize.Selection SELECTION =
      Initialize.read(new JsonObject(Map.of("rootUri", new JsonString("file:///site"))))
          .orElseThrow();

  @ParameterizedTest
  @EnumSource(LateCompletion.class)
  void cancelledWorkCannotSettleAReusedId(LateCompletion completion) throws IOException {
    var old = new CompletableFuture<LspSession.Reply>();
    var replacement = new CompletableFuture<LspSession.Reply>();
    var channel = new ScriptedChannel();
    channel.send(QUERY);
    channel.send(CANCEL);
    channel.send(QUERY);
    channel.send(SHUTDOWN);
    // Shutdown answers immediately and lets the accepted request finish before exit.
    channel.send(
        EXIT,
        () -> {
          completion.settle(old);
          replacement.complete(new LspSession.Success(NEW_RESULT));
        });

    assertEquals(0, channel.run(List.of(old, replacement)));
    assertEquals(
        List.of(
            JsonRpc.error(ID, -32800, "Request cancelled"),
            JsonRpc.result(SHUTDOWN_ID, JsonNull.NULL),
            JsonRpc.result(ID, NEW_RESULT)),
        channel.output);
    assertFalse(channel.closed);
  }

  @Test
  void completedIdCanBeReused() throws IOException {
    var first = new CompletableFuture<LspSession.Reply>();
    var second = new CompletableFuture<LspSession.Reply>();
    var channel = new ScriptedChannel();
    channel.send(QUERY);
    channel.send(CANCEL, () -> first.complete(new LspSession.Success(JsonNull.NULL)));
    channel.send(QUERY);
    channel.send(QUERY);
    channel.send(SHUTDOWN, () -> second.complete(new LspSession.Success(NEW_RESULT)));
    channel.send(EXIT);

    assertEquals(0, channel.run(List.of(first, second)));
    assertEquals(
        List.of(
            JsonRpc.result(ID, JsonNull.NULL),
            JsonRpc.error(ID, -32600, "Invalid Request"),
            JsonRpc.result(ID, NEW_RESULT),
            JsonRpc.result(SHUTDOWN_ID, JsonNull.NULL)),
        channel.output);
  }

  @ParameterizedTest
  @EnumSource(LateCompletion.class)
  void endedChildCannotAffectItsReplacement(LateCompletion completion) throws IOException {
    var old = new CompletableFuture<LspSession.Reply>();
    var stopped = new ScriptedChannel();
    stopped.send(QUERY);
    assertEquals(1, stopped.run(List.of(old)));

    var seed =
        new Workspace.Seed(
            0, Optional.empty(), Optional.empty(), Map.of(), Set.of(), Optional.empty());
    var begin = new LspSession.Begin(SELECTION, true, Optional.of(new Restart(seed, Set.of())));
    var replacement = new ScriptedChannel(begin);
    var answer = new CompletableFuture<LspSession.Reply>();
    replacement.send(QUERY);
    replacement.send(SHUTDOWN, () -> completion.settle(old));
    replacement.send(EXIT, () -> answer.complete(new LspSession.Success(NEW_RESULT)));

    assertEquals(0, replacement.run(List.of(answer)));
    assertEquals(
        List.of(JsonRpc.result(SHUTDOWN_ID, JsonNull.NULL), JsonRpc.result(ID, NEW_RESULT)),
        replacement.output);
    assertTrue(stopped.output.isEmpty());
    assertFalse(stopped.closed);
  }

  @Test
  void anActiveOperationFailureStillEndsTheSession() {
    var failure = new IOException("operation failed");
    var pending = new CompletableFuture<LspSession.Reply>();
    var channel = new ScriptedChannel();
    channel.send(QUERY);
    channel.send(SHUTDOWN, () -> pending.completeExceptionally(failure));

    var thrown = assertThrows(IOException.class, () -> channel.run(List.of(pending)));
    assertSame(failure, thrown.getCause());
    assertTrue(channel.closed);
    assertTrue(channel.output.isEmpty());
  }

  private static JsonObject request(JsonInteger id, String method) {
    return new JsonObject(
        Map.of("jsonrpc", new JsonString("2.0"), "id", id, "method", new JsonString(method)));
  }

  /// Outcomes a cancelled operation can still produce when its work ends.
  private enum LateCompletion {
    SUCCESS,
    REFUSAL,
    EXCEPTION;

    void settle(CompletableFuture<LspSession.Reply> operation) {
      boolean settled =
          switch (this) {
            case SUCCESS ->
                operation.complete(new LspSession.Success(new JsonString("old result")));
            case REFUSAL ->
                operation.complete(
                    new LspSession.Failure(-32803, "Refused", Optional.of(new JsonString("old"))));
            case EXCEPTION -> operation.completeExceptionally(new IOException("old failure"));
          };
      assertTrue(settled);
    }
  }

  /// Delivers real request envelopes with precise control of when operation futures settle.
  private static final class ScriptedChannel implements LspSession.Channel {
    private final Queue<Turn> input = new ArrayDeque<>();
    private final List<JsonObject> output = new ArrayList<>();
    private boolean closed;

    ScriptedChannel() {
      this(new LspSession.Begin(SELECTION, true, Optional.empty()));
    }

    ScriptedChannel(LspSession.Begin begin) {
      input.add(new Turn(begin, () -> {}));
      if (begin.restart().isPresent()) {
        input.add(new Turn(new LspSession.Activate(), () -> {}));
      }
    }

    void send(JsonObject message) {
      send(message, () -> {});
    }

    void send(JsonObject message, Runnable beforeRead) {
      var frame = new LspSession.Frame(CanonicalJson.readValue(CanonicalJson.write(message)));
      input.add(new Turn(frame, beforeRead));
    }

    int run(List<CompletableFuture<LspSession.Reply>> answers) throws IOException {
      return new LspSession(this, new ScriptedOperations(new ArrayDeque<>(answers))).run();
    }

    @Override
    public Optional<LspSession.Input> read() {
      if (closed || input.isEmpty()) {
        return Optional.empty();
      }
      Turn next = input.remove();
      next.beforeRead().run();
      return closed ? Optional.empty() : Optional.of(next.input());
    }

    @Override
    public void write(JsonObject message) {
      output.add(message);
    }

    @Override
    public void close() {
      closed = true;
    }
  }

  /// An event between reader turns, when the previously delivered input has been dispatched.
  private record Turn(LspSession.Input input, Runnable beforeRead) {}

  /// Supplies operations whose completion the test controls after dispatch.
  private record ScriptedOperations(Queue<CompletableFuture<LspSession.Reply>> answers)
      implements LspSession.Operations {
    @Override
    public void initialize(Initialize.Selection selection, LspSession.Output output) {}

    @Override
    public void initialized() {}

    @Override
    public void notification(LspSession.Call call) {}

    @Override
    public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
      assertEquals("ae/elements", call.method());
      return Optional.of(answers.remove());
    }

    @Override
    public void resynchronize() {}

    @Override
    public boolean resynchronizing() {
      return false;
    }
  }
}
