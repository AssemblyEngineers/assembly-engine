package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Builders of the JSON values the wire models convert to. An object keeps no order of its own, so
/// the canonical writer, not these builders, decides the order of its members.
final class Out {
  private Out() {}

  /// The canonical bytes of a body.
  static byte[] bytes(JsonValue body) {
    return CanonicalJson.write(body);
  }

  static JsonString string(String text) {
    return new JsonString(text);
  }

  static JsonInteger integer(long number) {
    return new JsonInteger(number);
  }

  /// The wire name of an enum constant, as [Node#choice] reads it.
  static JsonString wire(Enum<?> constant) {
    return new JsonString(Node.wireName(constant));
  }

  /// An array of the items each converted.
  static <T> JsonArray array(List<T> items, Function<T, JsonValue> toJson) {
    var elements = new ArrayList<JsonValue>();
    for (T item : items) {
      elements.add(toJson.apply(item));
    }
    return new JsonArray(elements);
  }

  /// An array of integers.
  static JsonArray integers(long... numbers) {
    var elements = new ArrayList<JsonValue>();
    for (long number : numbers) {
      elements.add(integer(number));
    }
    return new JsonArray(elements);
  }

  /// An object of the entries each converted, for an object whose keys the wire format leaves free.
  static <T> JsonObject object(Map<String, T> entries, Function<T, JsonValue> toJson) {
    var members = new LinkedHashMap<String, JsonValue>();
    for (Map.Entry<String, T> entry : entries.entrySet()) {
      members.put(entry.getKey(), toJson.apply(entry.getValue()));
    }
    return new JsonObject(members);
  }

  /// A builder for an object with the members the wire format names.
  static Members members() {
    return new Members();
  }

  /// The members of an object under construction.
  static final class Members {
    private final Map<String, JsonValue> members = new LinkedHashMap<>();

    Members put(String name, JsonValue value) {
      members.put(name, value);
      return this;
    }

    JsonObject build() {
      return new JsonObject(members);
    }
  }
}
