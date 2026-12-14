package org.assemblyengine.serve;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// A client protocol for the front's tests: frames of a `Content-Length` header alone, envelopes as
/// JSON-RPC reads them, and an `initialize` that accepts parameters with a `rootUri` and answers
/// with a fixed result.
final class TestProtocol implements ClientProtocol {
  /// The result the protocol gives an accepted `initialize`.
  static final JsonObject RESULT =
      new JsonObject(
          Map.of(
              "capabilities",
              new JsonObject(
                  Map.of(
                      "experimental",
                      new JsonObject(
                          Map.of("ae", new JsonObject(Map.of("protocol", new JsonInteger(1)))))))));

  @Override
  public Optional<byte[]> read(InputStream input) throws IOException {
    var header = new ByteArrayOutputStream();
    while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
      int next = input.read();
      if (next < 0) {
        if (header.size() == 0) {
          return Optional.empty();
        }
        throw new IOException("the stream ended inside a header");
      }
      header.write(next);
    }
    String text = header.toString(StandardCharsets.US_ASCII);
    int length = Integer.parseInt(text.substring("Content-Length: ".length(), text.indexOf('\r')));
    return Optional.of(input.readNBytes(length));
  }

  @Override
  public void write(OutputStream output, byte[] body) throws IOException {
    output.write(
        ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    output.write(body);
    output.flush();
  }

  @Override
  public Envelope envelope(byte[] body) {
    if (!(CanonicalJson.readValue(body) instanceof ReadResult.Accepted(JsonValue value))) {
      return new Unreadable();
    }
    if (!(value instanceof JsonObject message)
        || !(message.members().get("method") instanceof JsonString(String method))) {
      return new Invalid();
    }
    var params = Optional.ofNullable(message.members().get("params"));
    JsonValue id = message.members().get("id");
    return id == null ? new Notification(method, params) : new Request(id, method, params);
  }

  @Override
  public Optional<JsonObject> initialize(JsonValue params) {
    return params instanceof JsonObject object && object.members().containsKey("rootUri")
        ? Optional.of(RESULT)
        : Optional.empty();
  }
}
