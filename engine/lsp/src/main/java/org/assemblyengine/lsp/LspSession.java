package org.assemblyengine.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.workspace.KeptErrors;
import org.assemblyengine.workspace.MessageBound;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Runs one framed JSON-RPC session while editor operations complete asynchronously.
final class LspSession {
  private static final Logger LOG = LoggerFactory.getLogger(LspSession.class);

  private final Channel channel;
  private final Operations operations;
  private final PendingRequests requests = new PendingRequests();
  private final ColumnProbeRequests probes = new ColumnProbeRequests();
  private final AtomicReference<OutputState> outputState = new AtomicReference<>(new Healthy());
  private final Queue<CompletableFuture<?>> callbacks = new ConcurrentLinkedQueue<>();
  private State state = State.NEW;
  private boolean awaitingActivation;

  /// A session that reads framed messages from `input` and writes them to `output`.
  LspSession(InputStream input, OutputStream output, Operations operations) {
    this(new Framed(input, new LspTransport(input, output)), operations);
  }

  LspSession(Channel channel, Operations operations) {
    this.channel = channel;
    this.operations = operations;
  }

  /// Where a session reads what its client sends and writes what it sends the client.
  interface Channel {
    /// Reads the next input, or empty when the client's stream has ended.
    Optional<Input> read() throws IOException;

    /// Writes one complete protocol message.
    void write(JsonObject message) throws IOException;

    /// Writes one complete protocol message, or nothing at all when its body would be longer than
    /// `bound` bytes, and says whether it wrote.
    default boolean writeWithin(JsonObject message, int bound) throws IOException {
      if (CanonicalJson.writeWithin(message, bound).isEmpty()) return false;
      write(message);
      return true;
    }

    /// Ends the client's stream, so a reader waiting on it returns.
    void close() throws IOException;
  }

  /// One input of a session.
  sealed interface Input permits Frame, Begin, Resynchronize, Activate {}

  /// A framed message, read as JSON or refused.
  record Frame(ReadResult body) implements Input {}

  /// Starts a session whose `initialize` request another process answered, with the selection that
  /// request made.
  ///
  /// @param initialized whether the client has also sent `initialized`
  /// @param restart where an ended session left off, for a session that takes its place
  record Begin(Initialize.Selection selection, boolean initialized, Optional<Restart> restart)
      implements Input {}

  /// Requires fresh text without sending another parse error to the client.
  record Resynchronize() implements Input {}

  /// Starts compilation after replay.
  record Activate() implements Input {}

  /// The channel of a session that reads and writes framed messages itself.
  private record Framed(InputStream input, LspTransport transport) implements Channel {
    @Override
    public Optional<Input> read() throws IOException {
      return transport.read().map(message -> new Frame(message.body()));
    }

    @Override
    public void write(JsonObject message) throws IOException {
      transport.write(message);
    }

    @Override
    public boolean writeWithin(JsonObject message, int bound) throws IOException {
      Optional<byte[]> body = CanonicalJson.writeWithin(message, bound);
      if (body.isPresent()) transport.writeFrame(body.orElseThrow());
      return body.isPresent();
    }

    @Override
    public void close() throws IOException {
      input.close();
    }
  }

  /// The editor work supplied by the session's Engine integration.
  interface Operations {
    /// A direct world session can validate an explicitly requested identity before opening it.
    default boolean accepts(Initialize.Selection selection, JsonValue params) throws IOException {
      return true;
    }

    /// Selects the site's Engine after a valid initialize request.
    void initialize(Initialize.Selection selection, Output output) throws IOException;

    /// Takes up where an ended session left off, after [#initialize] and before the first compile.
    default void restore(Restart restart) throws IOException {}

    /// Starts the first compile after the client is initialized.
    void initialized() throws IOException;

    /// Applies an editor notification without producing a response.
    void notification(Call call) throws IOException;

    /// Starts a recognized request, or returns empty for an unknown method.
    Optional<CompletableFuture<Reply>> request(Call call) throws IOException;

    /// Supplies the pure saved-input probe for a compile child, with its own execution lifetime.
    default Optional<ColumnProbeRequests.Read> columnProbe() {
      return Optional.empty();
    }

    /// Requires fresh full text for the open buffers.
    void resynchronize() throws IOException;

    /// Whether any open buffer still needs fresh text.
    boolean resynchronizing();

    /// Whether this session accepts scene requests.
    default boolean acceptsSceneRequests() {
      return false;
    }
  }

  /// Writes a server notification on the session's framed output.
  interface Output {
    /// Publishes one complete protocol message.
    void send(JsonObject message) throws IOException;
  }

  /// A method and its optional JSON parameters.
  record Call(String method, Optional<JsonValue> params) {}

  /// An editor request's successful result or protocol error.
  sealed interface Reply permits Success, Failure {}

  /// The result of an editor request.
  record Success(JsonValue value) implements Reply {}

  /// A protocol error for an editor request, with structured data when the client can act on it.
  record Failure(int code, String message, Optional<JsonValue> data) implements Reply {
    /// An error with no data.
    Failure(int code, String message) {
      this(code, message, Optional.empty());
    }

    /// The complete error response for a request id.
    JsonObject response(JsonValue id) {
      return data.map(value -> JsonRpc.error(id, code, message, value))
          .orElseGet(() -> JsonRpc.error(id, code, message));
    }
  }

  /// Session states relevant to lifecycle requests.
  private enum State {
    NEW,
    INITIALIZING,
    ACTIVE,
    SHUTDOWN
  }

  /// Whether asynchronous output is healthy, has failed or belongs to an ended session.
  private sealed interface OutputState permits Healthy, OutputFailed, Ended {}

  /// Output has not failed.
  private record Healthy() implements OutputState {}

  /// The first asynchronous output failure.
  private record OutputFailed(IOException failure) implements OutputState {}

  /// The reader has finished, so no callback can report another failure to it.
  private record Ended() implements OutputState {}

  /// Reads until exit or EOF, returning the process status required by the lifecycle.
  int run() throws IOException {
    try {
      while (true) {
        Optional<Input> input = channel.read();
        if (input.isEmpty()) {
          if (outputState.get() instanceof OutputFailed failed) {
            throw failed.failure();
          }
          return state == State.SHUTDOWN ? 0 : 1;
        }
        boolean exit =
            switch (input.orElseThrow()) {
              case Frame(ReadResult.Refused _) -> {
                parseError();
                yield false;
              }
              case Frame(ReadResult.Accepted accepted) -> dispatch(JsonRpc.read(accepted.value()));
              case Begin begin -> {
                begin(begin);
                yield false;
              }
              case Resynchronize _ -> {
                operations.resynchronize();
                yield false;
              }
              case Activate _ -> {
                activate();
                yield false;
              }
            };
        if (exit) {
          return state == State.SHUTDOWN ? 0 : 1;
        }
      }
    } catch (IOException failure) {
      if (outputState.get() instanceof OutputFailed failed) {
        throw failed.failure();
      }
      throw failure;
    } catch (Error error) {
      // Before anything closes: a shutdown waits for the compiles, and one may never end.
      KeptErrors.raise(error);
      throw error;
    } finally {
      finishSession();
    }
  }

  /// Dispatches an envelope and reports whether the client requested exit.
  private boolean dispatch(JsonRpc.Incoming incoming) throws IOException {
    return switch (incoming) {
      case JsonRpc.Invalid _ -> {
        channel.write(JsonRpc.error(JsonNull.NULL, -32600, "Invalid Request"));
        yield false;
      }
      case JsonRpc.Request request -> {
        request(request);
        yield false;
      }
      case JsonRpc.Notification notification -> notification(notification);
    };
  }

  /// Handles lifecycle requests before handing editor methods to the Engine integration.
  private void request(JsonRpc.Request request) throws IOException {
    JsonValue id = request.id();
    if (state == State.SHUTDOWN) {
      channel.write(JsonRpc.error(id, -32600, "Invalid Request"));
    } else if (request.method().equals("initialize")) {
      initialize(request);
    } else if (state == State.NEW) {
      LOG.warn("refused a request that came before the session started");
      channel.write(JsonRpc.error(id, -32002, "Server not initialized"));
    } else if (request.method().equals("shutdown")) {
      state = State.SHUTDOWN;
      channel.write(JsonRpc.result(id, JsonNull.NULL));
    } else if (operations.resynchronizing()
        && (isEditorMethod(request.method())
            || (operations.acceptsSceneRequests()
                && isResyncSensitiveSceneMethod(request.method())))) {
      channel.write(JsonRpc.error(id, -32801, "Content modified"));
    } else {
      editorRequest(request);
    }
  }

  /// Validates the workspace before accepting the first initialize request.
  private void initialize(JsonRpc.Request request) throws IOException {
    if (state != State.NEW) {
      channel.write(JsonRpc.error(request.id(), -32600, "Invalid Request"));
      return;
    }
    Optional<Initialize.Selection> selection = request.params().flatMap(Initialize::read);
    if (selection.isEmpty()) {
      LOG.warn("refused to start the session: the parameters are not valid");
      channel.write(JsonRpc.error(request.id(), -32602, "Invalid params"));
      return;
    }
    Initialize.Selection accepted = selection.orElseThrow();
    try {
      if (!operations.accepts(accepted, request.params().orElseThrow())) {
        LOG.warn("refused to start the session: the client has another world, assembly or format");
        channel.write(JsonRpc.error(request.id(), -32602, "Invalid params"));
        return;
      }
    } catch (org.assemblyengine.engine.layout.WorldView.Invalid invalid) {
      var finding = invalid.finding();
      String message =
          finding.isPresent()
              ? FindingContext.openingMessage(finding.orElseThrow())
              : Objects.toString(invalid.getMessage(), "Invalid world");
      // The message of a finding quotes the design, and its code does not.
      LOG.warn(
          "refused to start the session: the world cannot be opened: {}",
          finding.isPresent() ? finding.orElseThrow().code().text() : message);
      channel.write(JsonRpc.error(request.id(), -32602, message));
      return;
    }
    operations.initialize(accepted, this::sendNotification);
    state = State.INITIALIZING;
    channel.write(
        JsonRpc.result(
            request.id(), Initialize.result(accepted.encoding(), accepted.client().rename())));
  }

  /// Starts a session whose `initialize` request another process answered, writing nothing, from
  /// where an ended session left off when it takes that one's place, and makes it active when the
  /// client has also sent `initialized`.
  private void begin(Begin begin) throws IOException {
    operations.initialize(begin.selection(), this::sendNotification);
    if (begin.restart().isPresent()) {
      operations.restore(begin.restart().orElseThrow());
    }
    state = State.INITIALIZING;
    if (begin.initialized()) {
      awaitingActivation = begin.restart().isPresent();
      if (!awaitingActivation) {
        operations.initialized();
      }
      state = State.ACTIVE;
    }
  }

  /// Starts the already initialized replacement after its carried inputs have been acted on.
  private void activate() throws IOException {
    if (awaitingActivation) {
      awaitingActivation = false;
      operations.initialized();
    }
  }

  /// Registers an asynchronous editor request so cancellation can win before its reply.
  private void editorRequest(JsonRpc.Request request) throws IOException {
    JsonValue id = request.id();
    var registered = requests.register(id);
    if (registered.isEmpty()) {
      channel.write(JsonRpc.error(id, -32600, "Invalid Request"));
      return;
    }
    var registration = registered.orElseThrow();
    callbacks.removeIf(CompletableFuture::isDone);
    callbacks.add(
        registration
            .response()
            .thenAccept(this::writeReply)
            .whenComplete((done, fault) -> endOnFault(fault)));
    var call = new Call(request.method(), request.params());
    if (startProbe(id, call, registration)) return;

    Optional<CompletableFuture<Reply>> answer = operations.request(call);
    if (answer.isEmpty()) {
      requests.fail(id, -32601, "Method not found");
      return;
    }
    callbacks.add(
        answer
            .orElseThrow()
            .handle((reply, failure) -> {
              settle(id, registration, reply, failure);
              return null;
            })
            .whenComplete((done, fault) -> endOnFault(fault)));
  }

  /// Ends the session when a callback threw. Nothing waits on a callback, so what it threw would
  /// otherwise be lost and its request never answered. The session does not answer instead, since a
  /// message may be half written.
  private void endOnFault(Throwable fault) {
    if (fault == null) return;
    KeptErrors.raiseMachineError(fault);
    failAsync(new IOException("editor reply failed", fault));
  }

  /// Attaches task cancellation before the reader can take another frame. The worker may finish
  /// immediately, but only the reader may cancel or clear the registration.
  private boolean startProbe(JsonValue id, Call call, PendingRequests.Registration registration) {
    if (!ColumnProbeRequests.METHOD.equals(call.method())) return false;
    var read = operations.columnProbe();
    if (read.isEmpty()) return false;
    registration.onCancel(
        probes.submit(
            call.params().orElse(JsonNull.NULL),
            read.orElseThrow(),
            (reply, failure) -> settle(id, registration, reply, failure)));
    return true;
  }

  /// A stale completion may neither answer a reused id nor close its session.
  private void settle(
      JsonValue id, PendingRequests.Registration registration, Reply reply, Throwable failure) {
    // Even for a request cancelled since, the process cannot go on.
    if (failure != null) KeptErrors.raiseMachineError(failure);
    if (!requests.claim(id, registration)) return;
    if (failure == null) {
      registration.response().complete(replyMessage(id, reply));
    } else {
      failAsync(new IOException("editor request failed", failure));
    }
  }

  /// Only editor and custom requests are gated during buffer resynchronization.
  private static boolean isEditorMethod(String method) {
    return switch (method) {
      case "textDocument/completion",
          "textDocument/hover",
          "textDocument/definition",
          "textDocument/references",
          "textDocument/prepareRename",
          "textDocument/rename",
          "textDocument/documentSymbol",
          "textDocument/formatting",
          "textDocument/codeAction",
          "ae/elements",
          "ae/elementCells",
          "ae/workspace/print",
          "ae/status" ->
          true;
      default -> false;
    };
  }

  /// The saved column probe does not use open buffers and can proceed during their resync.
  private static boolean isResyncSensitiveSceneMethod(String method) {
    return method.equals("ae/scene/designCells") || method.equals("ae/scene/tiles");
  }

  /// Echoes the wire id of the registration whose reply the operation claimed.
  private static JsonObject replyMessage(JsonValue id, Reply reply) {
    return switch (reply) {
      case Success success -> JsonRpc.result(id, success.value());
      case Failure failure -> failure.response(id);
    };
  }

  /// Handles lifecycle and cancellation notifications without blocking on editor requests.
  private boolean notification(JsonRpc.Notification notification) throws IOException {
    if (notification.method().equals("exit")) {
      return true;
    }
    if (state == State.NEW || state == State.SHUTDOWN) {
      return false;
    }
    if (notification.method().equals("initialized") && state == State.INITIALIZING) {
      operations.initialized();
      state = State.ACTIVE;
    } else if (notification.method().equals("$/cancelRequest")) {
      notification.params().ifPresent(this::cancel);
    } else if (state == State.ACTIVE && !notification.method().equals("initialized")) {
      operations.notification(new Call(notification.method(), notification.params()));
    }
    return false;
  }

  /// Ignores a cancellation whose parameters do not contain a valid request id.
  private void cancel(JsonValue params) {
    if (params instanceof JsonObject object) {
      JsonValue id = object.members().get("id");
      if (id instanceof JsonInteger || id instanceof JsonString || id instanceof JsonNull) {
        requests.cancel(id);
      }
    }
  }

  /// A malformed body invalidates open-buffer synchronization for the entire session.
  private void parseError() throws IOException {
    LOG.warn("refused a message that is not JSON");
    operations.resynchronize();
    channel.write(JsonRpc.error(JsonNull.NULL, -32700, "Parse error"));
    channel.write(JsonRpc.notification("ae/resync"));
  }

  /// Writes the reply to a request, or an error in its place when it is longer than a message may
  /// be. The id is free either way. An output failure reaches the reader, which closing its input
  /// wakes, with its cause.
  private synchronized void writeReply(JsonObject reply) {
    if (outputState.get() instanceof Ended) {
      return;
    }
    try {
      if (!channel.writeWithin(reply, MessageBound.BYTES)) {
        var limit = new JsonObject(Map.of("limit", new JsonInteger(MessageBound.BYTES)));
        var id = Objects.requireNonNull(reply.members().get("id"));
        channel.write(JsonRpc.error(id, -32803, "Response too large", limit));
      }
    } catch (IOException failure) {
      failAsync(failure);
    }
  }

  /// Forwards notification failures to both the publisher and the blocked reader.
  private synchronized void sendNotification(JsonObject message) throws IOException {
    if (outputState.get() instanceof Ended) {
      return;
    }
    try {
      channel.write(message);
    } catch (IOException failure) {
      failAsync(failure);
      throw failure;
    }
  }

  /// Retires the reader's registrations before the workspace closes and settles its waiters.
  private synchronized void finishSession() {
    outputState.set(new Ended());
    probes.stop();
    requests.clear();
    callbacks.clear();
  }

  /// Wakes a live reader without waiting for an output writer that may be blocked on the pipe.
  private void failAsync(IOException failure) {
    OutputState previous =
        outputState.getAndUpdate(
            state -> state instanceof Healthy ? new OutputFailed(failure) : state);
    if (previous instanceof Ended) {
      return;
    }
    try {
      channel.close();
    } catch (IOException closeFailure) {
      failure.addSuppressed(closeFailure);
    }
  }
}
