package org.assemblyengine.extension.api;

import java.util.Objects;
import java.util.regex.Pattern;

/// A name of the design language: a lowercase letter followed by lowercase letters, digits and
/// underscores, such as `beam` or `deck_2`. Element kinds, members, features, marks, slots, rules,
/// report contributors and elements are named by one, so a name that is not well formed cannot
/// reach the engine.
///
/// @param text the name's characters
public record Name(String text) {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  /// Checks the characters.
  ///
  /// @throws NullPointerException when the text is null
  /// @throws IllegalArgumentException when the text is not a lowercase letter followed by lowercase
  ///   letters, digits and underscores
  public Name {
    Objects.requireNonNull(text, "a name needs its text");
    if (!NAME.matcher(text).matches()) {
      throw new IllegalArgumentException(text + " is not a name of the design language");
    }
  }
}
