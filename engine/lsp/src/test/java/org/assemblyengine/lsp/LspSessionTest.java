package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.workspace.MessageBound;
import org.junit.jupiter.api.Test;

/// Tests lifecycle and resynchronization through framed session streams.
class LspSessionTest {
  @Test
  void replacementWaitsForClientInitializedAfterActivation() throws IOException {
    var events = new ArrayList<String>();
    var operations =
        new FakeOperations() {
          @Override
          public void restore(Restart restart) {
            events.add("restore");
          }

          @Override
          public void initialized() {
            events.add("initialized");
          }

          @Override
          public void notification(LspSession.Call call) {
            events.add(call.method());
          }
        };
    var selection =
        new Initialize.Selection(
            Path.of("/site"), SourcePositions.Encoding.UTF16, EditorWorkspaceTest.PLAIN_CLIENT);
    var restart =
        Restart.read(
            value(
                "{\"awaiting\":[],\"blocked\":null,\"buffers\":[],\"compile\":0,\"context\":null,\"published\":[],\"retained\":null}"));
    var inputs = new ArrayDeque<LspSession.Input>();
    inputs.add(new LspSession.Begin(selection, false, restart));
    inputs.add(new LspSession.Activate());
    inputs.add(
        new LspSession.Frame(
            new ReadResult.Accepted(value("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}"))));
    inputs.add(
        new LspSession.Frame(
            new ReadResult.Accepted(
                value("{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didSave\"}"))));
    var channel =
        new LspSession.Channel() {
          @Override
          public Optional<LspSession.Input> read() {
            return Optional.ofNullable(inputs.poll());
          }

          @Override
          public void write(JsonObject message) {}

          @Override
          public void close() {}
        };

    new LspSession(channel, operations).run();
    assertEquals(List.of("restore", "initialized", "textDocument/didSave"), events);
  }

  @Test
  void replayDispatchesBeforeWorkspaceStarts() throws IOException {
    var events = new ArrayList<String>();
    var operations =
        new FakeOperations() {
          @Override
          public void restore(Restart restart) {
            events.add("restore");
          }

          @Override
          public void initialized() {
            events.add("initialized");
          }

          @Override
          public void notification(LspSession.Call call) {
            events.add(call.method());
          }

          @Override
          public void resynchronize() {
            events.add("resynchronize");
          }
        };
    var selection =
        new Initialize.Selection(
            Path.of("/site"), SourcePositions.Encoding.UTF16, EditorWorkspaceTest.PLAIN_CLIENT);
    var restart =
        Restart.read(
            value(
                "{\"awaiting\":[],\"blocked\":null,\"buffers\":[],\"compile\":0,\"context\":null,\"published\":[],\"retained\":null}"));
    var inputs = new ArrayDeque<LspSession.Input>();
    inputs.add(new LspSession.Begin(selection, true, restart));
    inputs.add(
        new LspSession.Frame(
            new ReadResult.Accepted(
                value("{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\"}"))));
    inputs.add(new LspSession.Resynchronize());
    inputs.add(new LspSession.Activate());
    inputs.add(
        new LspSession.Frame(
            new ReadResult.Accepted(
                value("{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didSave\"}"))));
    var channel =
        new LspSession.Channel() {
          @Override
          public Optional<LspSession.Input> read() {
            return Optional.ofNullable(inputs.poll());
          }

          @Override
          public void write(JsonObject message) {}

          @Override
          public void close() {}
        };

    new LspSession(channel, operations).run();
    assertEquals(
        List.of(
            "restore",
            "textDocument/didChange",
            "resynchronize",
            "initialized",
            "textDocument/didSave"),
        events);
  }

  @Test
  void rejectsMultipleWorkspaceFoldersAndAcceptsTheNextInitialize() throws IOException {
    var input = new ByteArrayOutputStream();
    frame(
        input,
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"workspaceFolders\":[{\"uri\":\"file:///first\"},{\"uri\":\"file:///second\"}]}}");
    frame(
        input,
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
            + SiteFolder.URI
            + "\"}}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var output = new ByteArrayOutputStream();
    var operations = new FakeOperations();

    int status =
        new LspSession(new ByteArrayInputStream(input.toByteArray()), output, operations).run();
    List<String> messages = messages(output.toByteArray());

    assertEquals(0, status);
    assertEquals(1, operations.initialized);
    assertEquals(3, messages.size());
    assertEquals(
        "{\"error\":{\"code\":-32602,\"message\":\"Invalid params\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
        messages.get(0));
    assertEquals(
        JsonRpc.result(
            new JsonInteger(2),
            Initialize.result(
                SourcePositions.Encoding.UTF16, Initialize.RenamePreparation.UNSTATED)),
        value(messages.get(1)));
    assertEquals(JsonRpc.result(new JsonInteger(3), JsonNull.NULL), value(messages.get(2)));
  }

  @Test
  void servesLifecycleRequestsAndIgnoresUnknownNotifications() throws IOException {
    var input = new ByteArrayOutputStream();
    frame(input, "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"unknown\"}");
    frame(
        input,
        "{ \"method\": \"initialize\", \"id\": 1, \"params\": {\"rootUri\":\""
            + SiteFolder.URI
            + "\",\"capabilities\":{}}, \"jsonrpc\":\"2.0\" }");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"unknown\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"unknown\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"unknown\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var output = new ByteArrayOutputStream();
    var operations = new FakeOperations();

    int status =
        new LspSession(new ByteArrayInputStream(input.toByteArray()), output, operations).run();
    List<String> messages = messages(output.toByteArray());

    assertEquals(0, status);
    assertEquals(1, operations.initialized);
    assertEquals(5, messages.size());
    assertEquals(
        "{\"error\":{\"code\":-32002,\"message\":\"Server not initialized\"},\"id\":9,\"jsonrpc\":\"2.0\"}",
        messages.get(0));
    assertEquals(
        "{\"error\":{\"code\":-32601,\"message\":\"Method not found\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
        messages.get(2));
    assertEquals("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null}", messages.get(3));
    assertEquals(
        "{\"error\":{\"code\":-32600,\"message\":\"Invalid Request\"},\"id\":4,\"jsonrpc\":\"2.0\"}",
        messages.get(4));
  }

  @Test
  void malformedBodyReturnsParseErrorAndRequestsResynchronization() throws IOException {
    var input = new ByteArrayOutputStream();
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"x\",\"params\":\"\\ud800\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var output = new ByteArrayOutputStream();
    var operations = new FakeOperations();

    int status =
        new LspSession(new ByteArrayInputStream(input.toByteArray()), output, operations).run();

    assertEquals(1, status);
    assertEquals(1, operations.resyncs);
    assertEquals(
        List.of(
            "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}"),
        messages(output.toByteArray()));
  }

  @Test
  void resynchronizationGatesEditorRequestsButNotUnknownMethods() throws IOException {
    var input = new ByteArrayOutputStream();
    frame(
        input,
        "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
            + SiteFolder.URI
            + "\"}}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
    frame(input, "{\"broken\":\"\\ud800\"}");
    frame(input, "{\"id\":2,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}");
    frame(input, "{\"id\":3,\"jsonrpc\":\"2.0\",\"method\":\"unknown\"}");
    frame(input, "{\"id\":4,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/designCells\"}");
    frame(input, "{\"id\":5,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/tiles\"}");
    frame(input, "{\"id\":6,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/probeColumns\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var output = new ByteArrayOutputStream();
    var operations =
        new FakeOperations() {
          @Override
          public boolean resynchronizing() {
            return true;
          }

          @Override
          public boolean acceptsSceneRequests() {
            return true;
          }

          @Override
          public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
            if (call.method().equals("ae/scene/probeColumns")) {
              return Optional.of(
                  CompletableFuture.completedFuture(new LspSession.Success(JsonNull.NULL)));
            }
            return super.request(call);
          }
        };

    int status =
        new LspSession(new ByteArrayInputStream(input.toByteArray()), output, operations).run();
    List<String> messages = messages(output.toByteArray());

    assertEquals(1, status);
    assertEquals(
        "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
        messages.get(3));
    assertEquals(
        "{\"error\":{\"code\":-32601,\"message\":\"Method not found\"},\"id\":3,\"jsonrpc\":\"2.0\"}",
        messages.get(4));
    assertEquals(
        "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":4,\"jsonrpc\":\"2.0\"}",
        messages.get(5));
    assertEquals(
        "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":5,\"jsonrpc\":\"2.0\"}",
        messages.get(6));
    assertEquals("{\"id\":6,\"jsonrpc\":\"2.0\",\"result\":null}", messages.get(7));
  }

  @Test
  void ordinarySessionDoesNotGateUnknownSceneRequestsDuringResynchronization() throws IOException {
    var input = new ByteArrayOutputStream();
    frame(
        input,
        "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
            + SiteFolder.URI
            + "\"}}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
    frame(input, "{\"id\":2,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/designCells\"}");
    frame(input, "{\"id\":3,\"jsonrpc\":\"2.0\",\"method\":\"ae/scene/tiles\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var output = new ByteArrayOutputStream();
    var operations =
        new FakeOperations() {
          @Override
          public boolean resynchronizing() {
            return true;
          }
        };
    new LspSession(new ByteArrayInputStream(input.toByteArray()), output, operations).run();
    var messages = messages(output.toByteArray());
    assertEquals(
        "{\"error\":{\"code\":-32601,\"message\":\"Method not found\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
        messages.get(1));
    assertEquals(
        "{\"error\":{\"code\":-32601,\"message\":\"Method not found\"},\"id\":3,\"jsonrpc\":\"2.0\"}",
        messages.get(2));
  }

  @Test
  void cancelsAnOutstandingRequestWhileTheReaderContinues() throws Exception {
    var input = new PipedInputStream();
    var clientOutput = new PipedOutputStream(input);
    var clientInput = new PipedInputStream();
    var output = new PipedOutputStream(clientInput);
    var pool = Executors.newFixedThreadPool(2);
    var answer = new CompletableFuture<LspSession.Reply>();
    var operations =
        new FakeOperations() {
          @Override
          public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
            return call.method().equals("ae/elements") ? Optional.of(answer) : Optional.empty();
          }
        };
    try (input;
        clientOutput;
        clientInput;
        output) {
      var server = pool.submit(() -> new LspSession(input, output, operations).run());
      var client = new LspTransport(clientInput, clientOutput);
      client.write(
          value(
              "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                  + SiteFolder.URI
                  + "\"}}"));
      var initialize = pool.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertInstanceOf(JsonObject.class, ((ReadResult.Accepted) initialize.body()).value());

      client.write(value("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}"));
      client.write(value("{\"id\":7,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}"));
      client.write(
          value("{\"jsonrpc\":\"2.0\",\"method\":\"$/cancelRequest\",\"params\":{\"id\":7}}"));
      var cancelled = pool.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          JsonRpc.error(new JsonInteger(7), -32800, "Request cancelled"),
          ((ReadResult.Accepted) cancelled.body()).value());

      answer.complete(new LspSession.Success(JsonNull.NULL));
      client.write(value("{\"id\":8,\"jsonrpc\":\"2.0\",\"method\":\"shutdown\"}"));
      var shutdown = pool.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          JsonRpc.result(new JsonInteger(8), JsonNull.NULL),
          ((ReadResult.Accepted) shutdown.body()).value());
      client.write(value("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      assertEquals(0, server.get(5, TimeUnit.SECONDS));
      output.close();
      assertTrue(pool.submit(client::read).get(5, TimeUnit.SECONDS).isEmpty());
    } finally {
      pool.shutdownNow();
      assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void refusesAReplyLongerThanAMessageMayBeAndFreesItsId() throws IOException {
    // The same result is one byte longer under the id 10 than under the id 1.
    int empty = CanonicalJson.write(JsonRpc.result(new JsonInteger(1), new JsonString(""))).length;
    var result = new JsonString("x".repeat(MessageBound.BYTES - empty));
    var operations =
        new FakeOperations() {
          @Override
          public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
            return Optional.of(CompletableFuture.completedFuture(new LspSession.Success(result)));
          }
        };
    var channel =
        new Scripted(
            "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}",
            "{\"id\":10,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}",
            "{\"id\":10,\"jsonrpc\":\"2.0\",\"method\":\"shutdown\"}");

    new LspSession(channel, operations).run();

    // Which replies were results comes first, since a failure that prints the long one runs out of
    // memory.
    assertEquals(
        List.of(true, false, true),
        channel.written.stream().map(message -> message.members().containsKey("result")).toList());
    var limit = new JsonObject(Map.of("limit", new JsonInteger(MessageBound.BYTES)));
    assertEquals(
        JsonRpc.error(new JsonInteger(10), -32803, "Response too large", limit),
        channel.written.get(1));
    assertEquals(JsonRpc.result(new JsonInteger(10), JsonNull.NULL), channel.written.get(2));
  }

  /// A session over streams frames each reply itself, apart from any other channel.
  @Test
  void holdsTheFramedRepliesOfItsOwnStreamsToTheSameBound() throws IOException {
    int empty = CanonicalJson.write(JsonRpc.result(new JsonInteger(1), new JsonString(""))).length;
    var result = new JsonString("x".repeat(MessageBound.BYTES - empty));
    var operations =
        new FakeOperations() {
          @Override
          public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
            return Optional.of(CompletableFuture.completedFuture(new LspSession.Success(result)));
          }
        };
    var input = new ByteArrayOutputStream();
    frame(
        input,
        "{\"id\":0,\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
            + SiteFolder.URI
            + "\"}}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
    frame(input, "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}");
    frame(input, "{\"id\":10,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}");
    // The bodies too long to keep are left out, so that a failure can print what was written.
    var written = new ByteArrayOutputStream();
    var output =
        new OutputStream() {
          @Override
          public void write(int b) {
            written.write(b);
          }

          @Override
          public void write(byte[] bytes, int offset, int length) {
            if (length < 1_000) written.write(bytes, offset, length);
          }
        };

    new LspSession(new ByteArrayInputStream(input.toByteArray()), output, operations).run();

    var limit = new JsonObject(Map.of("limit", new JsonInteger(MessageBound.BYTES)));
    var refused = new ByteArrayOutputStream();
    var error = JsonRpc.error(new JsonInteger(10), -32803, "Response too large", limit);
    frame(refused, new String(CanonicalJson.write(error), StandardCharsets.UTF_8));
    String replies = written.toString(StandardCharsets.UTF_8);
    assertEquals(
        "Content-Length: "
            + MessageBound.BYTES
            + "\r\n\r\n"
            + refused.toString(StandardCharsets.UTF_8),
        replies.substring(replies.indexOf("Content-Length: ", 1)));
  }

  @Test
  void endsWithTheFaultWhenWritingAReplyThrows() {
    var operations =
        new FakeOperations() {
          @Override
          public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
            return Optional.of(
                CompletableFuture.completedFuture(new LspSession.Success(JsonNull.NULL)));
          }
        };
    var channel =
        new Scripted("{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}") {
          @Override
          public void write(JsonObject message) {
            throw new IllegalStateException("no room");
          }
        };

    var failure = assertThrows(IOException.class, () -> new LspSession(channel, operations).run());

    assertEquals("no room", failure.getCause().getCause().getMessage());
    assertTrue(channel.closed);
  }

  @Test
  void endsWithTheFaultWhenAnOperationAnswersWithNothing() {
    var operations =
        new FakeOperations() {
          @Override
          public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
            return Optional.of(CompletableFuture.completedFuture(null));
          }
        };
    var channel = new Scripted("{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"ae/elements\"}");

    var failure = assertThrows(IOException.class, () -> new LspSession(channel, operations).run());

    assertEquals("editor reply failed", failure.getMessage());
    assertTrue(channel.closed);
  }

  private static JsonValue value(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static void frame(ByteArrayOutputStream output, String text) throws IOException {
    byte[] body = text.getBytes(StandardCharsets.UTF_8);
    output.write(
        ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    output.write(body);
  }

  private static List<String> messages(byte[] bytes) throws IOException {
    var transport = new LspTransport(new ByteArrayInputStream(bytes), new ByteArrayOutputStream());
    var messages = new ArrayList<String>();
    for (Optional<LspTransport.Message> message = transport.read();
        message.isPresent();
        message = transport.read()) {
      var accepted = (ReadResult.Accepted) message.orElseThrow().body();
      messages.add(new String(CanonicalJson.write(accepted.value()), StandardCharsets.UTF_8));
    }
    return messages;
  }

  /// A channel of an active session that reads the given frames and keeps what is written to it.
  private static class Scripted implements LspSession.Channel {
    private final ArrayDeque<LspSession.Input> inputs = new ArrayDeque<>();
    final List<JsonObject> written = new ArrayList<>();
    boolean closed;

    Scripted(String... frames) {
      var selection =
          new Initialize.Selection(
              Path.of("/site"), SourcePositions.Encoding.UTF16, EditorWorkspaceTest.PLAIN_CLIENT);
      inputs.add(new LspSession.Begin(selection, true, Optional.empty()));
      for (String frame : frames) {
        inputs.add(new LspSession.Frame(new ReadResult.Accepted(value(frame))));
      }
    }

    @Override
    public Optional<LspSession.Input> read() {
      return Optional.ofNullable(inputs.poll());
    }

    @Override
    public void write(JsonObject message) {
      written.add(message);
    }

    @Override
    public void close() {
      closed = true;
    }
  }

  /// An operation boundary that recognizes no editor methods.
  private static class FakeOperations implements LspSession.Operations {
    private int initialized;
    private int resyncs;

    @Override
    public void initialize(Initialize.Selection selection, LspSession.Output output) {}

    @Override
    public void initialized() {
      initialized++;
    }

    @Override
    public void notification(LspSession.Call call) {}

    @Override
    public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call) {
      return Optional.empty();
    }

    @Override
    public void resynchronize() {
      resyncs++;
    }

    @Override
    public boolean resynchronizing() {
      return false;
    }
  }
}
