package org.assemblyengine.canonical.json;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/// The depth rule shared by arrays and objects: no value nests deeper than [JsonValue#MAX_DEPTH].
final class Nesting {
  private Nesting() {}

  /// The record component owns the depth with the immutable children it describes. Sharing a child
  /// with another container can then use its depth without walking its descendants.
  static final class Elements extends AbstractList<JsonValue> implements RandomAccess {
    private final JsonValue[] values;
    final int depth;

    /// Only an existing immutable copy has a validated depth that can be reused.
    static Elements copyOf(List<JsonValue> elements) {
      return elements instanceof Elements copy ? copy : new Elements(elements);
    }

    /// Copy through a JDK immutable list so even a caller's toArray cannot retain our storage.
    private Elements(List<JsonValue> elements) {
      var copy = List.copyOf(elements);
      depth = depthOf(copy);
      values = copy.toArray(JsonValue[]::new);
    }

    @Override
    public int size() {
      return values.length;
    }

    @Override
    public JsonValue get(int index) {
      return values[index];
    }

    @Override
    public boolean contains(Object value) {
      return indexOf(value) >= 0;
    }

    @Override
    public int indexOf(Object value) {
      return super.indexOf(Objects.requireNonNull(value));
    }

    @Override
    public int lastIndexOf(Object value) {
      return super.lastIndexOf(Objects.requireNonNull(value));
    }
  }

  /// The ordered map is private from construction. Its unmodifiable entry view also protects values
  /// from replacement through Map.Entry.setValue.
  static final class Members extends AbstractMap<String, JsonValue> {
    private final Map<String, JsonValue> values;
    final int depth;

    /// Only an existing immutable copy has a validated depth that can be reused.
    static Members copyOf(Map<String, JsonValue> members) {
      return members instanceof Members copy ? copy : new Members(members);
    }

    /// Validate the keys while putting the copy in canonical order.
    private Members(Map<String, JsonValue> members) {
      var ordered = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
      for (var member : members.entrySet()) {
        String key = Objects.requireNonNull(member.getKey(), "an object key cannot be null");
        JsonString.requireCodePoints(key);
        ordered.put(
            key, Objects.requireNonNull(member.getValue(), "an object value cannot be null"));
      }
      depth = depthOf(ordered.values());
      values = Collections.unmodifiableMap(ordered);
    }

    @Override
    public Set<Entry<String, JsonValue>> entrySet() {
      return values.entrySet();
    }

    @Override
    public Set<String> keySet() {
      return values.keySet();
    }

    @Override
    public Collection<JsonValue> values() {
      return values.values();
    }

    @Override
    public @Nullable JsonValue get(Object key) {
      return values.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      return values.containsKey(key);
    }

    @Override
    public int size() {
      return values.size();
    }
  }

  /// The depth of a container holding these children, refusing one deeper than the limit.
  private static int depthOf(Collection<JsonValue> children) {
    int deepest = 0;
    for (JsonValue child : children) {
      deepest = Math.max(deepest, child.depth());
    }
    int depth = deepest + 1;
    if (depth > JsonValue.MAX_DEPTH) {
      throw new IllegalArgumentException(
          "a value is nested " + depth + " deep, more than " + JsonValue.MAX_DEPTH);
    }
    return depth;
  }
}
