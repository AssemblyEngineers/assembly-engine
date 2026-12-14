package org.assemblyengine.canonical.json;

/// A value of canonical JSON: null, a boolean, a 64-bit integer, a string, an array or an object,
/// and nothing else.
///
/// Each kind checks the value rules when it is built, so a `JsonValue` that exists is a value and
/// the writer never has a non-value to refuse.
public sealed interface JsonValue
    permits JsonNull, JsonBoolean, JsonInteger, JsonString, JsonArray, JsonObject {
  /// The deepest a value may be nested.
  int MAX_DEPTH = 512;

  /// The nesting depth of this value: 0 for null, a boolean, an integer and a string, and 1 more
  /// than the greatest depth among the elements or member values of an array or object, 1 when it
  /// is empty.
  default int depth() {
    return 0;
  }
}
