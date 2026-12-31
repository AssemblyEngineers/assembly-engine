package org.assemblyengine.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// The language server's framing, its reading of JSON-RPC envelopes and its answer to `initialize`,
/// for a process that reads a client's messages and relays them to another process that serves
/// them. Such a process reads, refuses and answers these exactly as `ae lsp` does.
public final class LspProtocol {
  private LspProtocol() {}

  /// What a client's message is once its body is read as JSON-RPC.
  public sealed interface Envelope permits Request, Notification, Invalid, Unreadable {}

  /// A request, whose id its response echoes.
  public record Request(JsonValue id, String method, Optional<JsonValue> params)
      implements Envelope {}

  /// A notification, which gets no response.
  public record Notification(String method, Optional<JsonValue> params) implements Envelope {}

  /// A JSON value that is neither a request nor a notification, answered with `Invalid Request`.
  public record Invalid() implements Envelope {}

  /// A body that is not JSON, answered with `Parse error`, after which every open document must
  /// send its text again.
  public record Unreadable() implements Envelope {}

  /// Reads one framed body, or empty when the stream ends between messages. A malformed frame ends
  /// the stream with an [IOException].
  public static Optional<byte[]> read(InputStream input) throws IOException {
    return new LspTransport(input, OutputStream.nullOutputStream()).readFrame();
  }

  /// Frames a body that is already canonical JSON and writes it.
  public static void write(OutputStream output, byte[] body) throws IOException {
    new LspTransport(InputStream.nullInputStream(), output).writeFrame(body);
  }

  /// Reads a body as JSON and then as a JSON-RPC envelope.
  public static Envelope envelope(byte[] body) {
    return switch (CanonicalJson.readValue(body)) {
      case ReadResult.Refused _ -> new Unreadable();
      case ReadResult.Accepted accepted ->
          switch (JsonRpc.read(accepted.value())) {
            case JsonRpc.Request request ->
                new Request(request.id(), request.method(), request.params());
            case JsonRpc.Notification notification ->
                new Notification(notification.method(), notification.params());
            case JsonRpc.Invalid _ -> new Invalid();
          };
    };
  }

  /// The language server's result for the parameters of an `initialize` request, or empty when it
  /// refuses them with `Invalid params`.
  public static Optional<JsonObject> initialize(JsonValue params) {
    return Initialize.read(params)
        .map(selection -> Initialize.result(selection.encoding(), selection.client().rename()));
  }

  /// The serving front must agree with the folder the compiler will actually read.
  public static Optional<Path> workspace(JsonValue params) {
    return Initialize.read(params).map(Initialize.Selection::site);
  }
}
