package org.assemblyengine.serve;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;

/// What waits in the queue of the compile process or of the worker until the child takes it.
sealed interface Entry permits Relayed, Starting, Unparsed, Activating {
  /// The bytes of message body the entry counts toward its queue's bound.
  long size();

  /// The frame the child is handed for the entry.
  Outbound outbound();

  /// The id of the request the entry is, or empty for any other entry.
  default Optional<JsonValue> request() {
    return Optional.empty();
  }
}
