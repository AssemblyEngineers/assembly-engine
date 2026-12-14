package org.assemblyengine.canonical.json;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/// Members, each a key and a value, with distinct keys and no deeper nesting than the limit.
///
/// The members are held in code point order of their keys, which is the order the canonical bytes
/// write them in. Two keys are the same exactly when they have the same code points, which for
/// strings without a lone surrogate is `String.equals`.
///
/// @param members the members in key order; copied, and no key or value is null
public record JsonObject(Map<String, JsonValue> members) implements JsonValue {
  /// Copies the members into key order and refuses a lone surrogate in a key or a nesting deeper
  /// than the limit.
  public JsonObject {
    var ordered = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, JsonValue> member : members.entrySet()) {
      String key = Objects.requireNonNull(member.getKey(), "an object key cannot be null");
      JsonString.requireCodePoints(key);
      ordered.put(key, Objects.requireNonNull(member.getValue(), "an object value cannot be null"));
    }

    Nesting.depthOf(ordered.values());

    members = Collections.unmodifiableMap(new TreeMap<>(ordered));
  }

  @Override
  public int depth() {
    return Nesting.depthOf(members.values());
  }
}
