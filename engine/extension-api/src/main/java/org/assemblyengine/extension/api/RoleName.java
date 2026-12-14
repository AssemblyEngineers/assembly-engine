package org.assemblyengine.extension.api;

import java.util.Objects;
import java.util.regex.Pattern;

/// The name of a role: the last segment of the id of the component that registered it, a colon and
/// the role's name within that component, such as `shapes:frame`. Each half is a [Name].
///
/// @param text the role name's characters
public record RoleName(String text) {
  private static final Pattern ROLE = Pattern.compile("[a-z][a-z0-9_]*:[a-z][a-z0-9_]*");

  /// Checks the characters.
  ///
  /// @throws NullPointerException when the text is null
  /// @throws IllegalArgumentException when the text is not two names of the design language joined
  ///   by a colon
  public RoleName {
    Objects.requireNonNull(text, "a role name needs its text");
    if (!ROLE.matcher(text).matches()) {
      throw new IllegalArgumentException(text + " is not two names joined by a colon");
    }
  }
}
