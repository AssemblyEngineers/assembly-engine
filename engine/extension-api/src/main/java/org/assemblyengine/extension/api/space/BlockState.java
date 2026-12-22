package org.assemblyengine.extension.api.space;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/// The content a part gives a cell: a block and the properties it sets. A property it does not set
/// takes its value from the block's default state.
///
/// @param block the block's resource id, such as `minecraft:stone`
/// @param properties the properties it sets, by name, iterating in code point order of the names
///   whatever order the map it was made from iterates in
public record BlockState(String block, Map<String, String> properties) {
  /// Checks the block and copies the properties into the order the map iterates in.
  ///
  /// @throws NullPointerException when the block, the properties, or a name or value of one is null
  public BlockState {
    Objects.requireNonNull(block, "a block state needs a block");
    Objects.requireNonNull(properties, "a block state needs its properties");

    var ordered = new TreeMap<String, String>(BlockState::compareCodePoints);

    for (var entry : properties.entrySet()) {
      ordered.put(
          Objects.requireNonNull(entry.getKey(), "a property needs a name"),
          Objects.requireNonNull(entry.getValue(), "a property needs a value"));
    }

    properties = Collections.unmodifiableSortedMap(new TreeMap<>(ordered));
  }

  /// What the state gives a property, or the given value when it does not set that property. This
  /// is how a component reads one property, since the classes it may name give it no way to look
  /// one up in [#properties()].
  ///
  /// A state a lowerer builds holds only the properties it sets, so a property it leaves to the
  /// block's default gives `otherwise`. A state read from a plan or a snapshot holds the properties
  /// recorded there.
  ///
  /// A component that calls this declares extension API 0.5.24 or later.
  ///
  /// @param name the property's name
  /// @param otherwise the value to give when the state does not set the property
  /// @return the property's value, or `otherwise`
  /// @throws NullPointerException when the name or `otherwise` is null
  public String property(String name, String otherwise) {
    Objects.requireNonNull(name, "a property needs a name");
    Objects.requireNonNull(otherwise, "a property needs a value");

    return properties.getOrDefault(name, otherwise);
  }

  /// Orders strings by code point, as the rest of the engine orders names. `String.compareTo`
  /// orders by UTF-16 code unit, which puts a supplementary character before U+FF61. This module
  /// requires no other, so it cannot share the engine's comparator.
  private static int compareCodePoints(String a, String b) {
    int i = 0;
    int j = 0;

    while (i < a.length() && j < b.length()) {
      int x = a.codePointAt(i);
      int y = b.codePointAt(j);
      if (x != y) {
        return Integer.compare(x, y);
      }
      i += Character.charCount(x);
      j += Character.charCount(y);
    }

    // One string is exhausted, so the one with characters left is longer and comes after.
    return Integer.compare(a.length() - i, b.length() - j);
  }
}
