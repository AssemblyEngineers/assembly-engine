package org.assemblyengine.canonical.json;

import java.util.Objects;
import java.util.OptionalInt;

/// A sequence of Unicode code points, with no surrogate code point among them. A Java string holds
/// a lone surrogate without complaint, so this record refuses one.
///
/// @param value the code points, as the string holds them with no normalization
public record JsonString(String value) implements JsonValue {
  /// Refuses a string with a lone surrogate.
  public JsonString {
    Objects.requireNonNull(value, "a JSON string needs its text");
    requireCodePoints(value);
  }

  /// Refuses a string with a lone surrogate, for the strings that are not values themselves, such
  /// as the keys of an object.
  static void requireCodePoints(String text) {
    OptionalInt at = loneSurrogate(text);
    if (at.isPresent()) {
      throw new IllegalArgumentException(
          "the string holds a lone surrogate at index "
              + at.getAsInt()
              + ", which a JSON string cannot hold");
    }
  }

  /// The index of the first surrogate that is not half of a pair, if there is one.
  static OptionalInt loneSurrogate(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean paired =
          Character.isHighSurrogate(c)
              && i + 1 < text.length()
              && Character.isLowSurrogate(text.charAt(i + 1));
      if (paired) {
        i++;
      } else if (Character.isSurrogate(c)) {
        return OptionalInt.of(i);
      }
    }
    return OptionalInt.empty();
  }
}
