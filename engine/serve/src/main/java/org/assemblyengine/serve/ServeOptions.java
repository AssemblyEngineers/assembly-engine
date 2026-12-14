package org.assemblyengine.serve;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;

/// The options of `ae serve` that a client gives in `initializationOptions.ae.serve`.
///
/// @param compileLimit the seconds a compile may run before its process is ended
record ServeOptions(int compileLimit) {
  /// The compile limit when the client gives none, two minutes.
  static final int DEFAULT_LIMIT = 120;

  /// The largest compile limit a client may give, one day.
  static final int LONGEST_LIMIT = 86400;

  /// Reads the options from the parameters of `initialize`, or empty when they are refused: when
  /// `serve` is present and not an object, or its `compileLimit` is present and not a whole number
  /// of seconds from 1 to a day. Parameters that hold no `serve` give the default.
  static Optional<ServeOptions> read(JsonValue params) {
    Optional<JsonValue> serve = member(params, "initializationOptions", "ae", "serve");
    if (serve.isEmpty()) {
      return Optional.of(new ServeOptions(DEFAULT_LIMIT));
    }
    if (!(serve.orElseThrow() instanceof JsonObject options)) {
      return Optional.empty();
    }

    JsonValue limit = options.members().get("compileLimit");
    if (limit == null) {
      return Optional.of(new ServeOptions(DEFAULT_LIMIT));
    }
    if (limit instanceof JsonInteger(long seconds) && seconds >= 1 && seconds <= LONGEST_LIMIT) {
      return Optional.of(new ServeOptions((int) seconds));
    }
    return Optional.empty();
  }

  /// A member reached through nested objects, or empty when a step is absent or not an object.
  private static Optional<JsonValue> member(JsonValue value, String... names) {
    JsonValue current = value;
    for (String name : names) {
      if (!(current instanceof JsonObject object) || !object.members().containsKey(name)) {
        return Optional.empty();
      }
      current = object.members().get(name);
    }
    return Optional.of(current);
  }
}
