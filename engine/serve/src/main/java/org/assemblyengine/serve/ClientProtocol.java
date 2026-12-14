package org.assemblyengine.serve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;

/// The language server's protocol as `ae serve` speaks it with its client: how a message is framed,
/// what its body is as JSON-RPC, and what the language server answers to `initialize`. The front
/// relays the protocol and serves none of it, so it reads and refuses messages exactly as the
/// language server does.
public interface ClientProtocol {
  /// What a client's message is once its body is read as JSON-RPC.
  sealed interface Envelope permits Request, Notification, Invalid, Unreadable {}

  /// A request, whose id its response echoes.
  record Request(JsonValue id, String method, Optional<JsonValue> params) implements Envelope {}

  /// A notification, which gets no response.
  record Notification(String method, Optional<JsonValue> params) implements Envelope {}

  /// A JSON value that is neither a request nor a notification.
  record Invalid() implements Envelope {}

  /// A body that is not JSON.
  record Unreadable() implements Envelope {}

  /// Reads one framed body, or empty when the stream ends between messages. A malformed frame ends
  /// the stream with an [IOException].
  Optional<byte[]> read(InputStream input) throws IOException;

  /// Frames a canonical JSON body and writes it.
  void write(OutputStream output, byte[] body) throws IOException;

  /// Reads a body as JSON and then as JSON-RPC.
  Envelope envelope(byte[] body);

  /// The language server's result for the parameters of `initialize`, or empty when it refuses them
  /// with `Invalid params`.
  Optional<JsonObject> initialize(JsonValue params);
}
