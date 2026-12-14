package org.assemblyengine.serve;

import org.assemblyengine.canonical.json.JsonObject;

/// A frame the front writes to a child.
sealed interface Outbound permits Outbound.Message, Outbound.Control {
  /// A message, its body as it was read.
  final class Message implements Outbound {
    private final byte[] body;

    Message(byte[] body) {
      this.body = body;
    }

    byte[] body() {
      return body;
    }
  }

  /// A control frame.
  record Control(JsonObject value) implements Outbound {}
}
