package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.extension.api.Name;

/// The setting associated with a stop in the solve's captured design.
///
/// @param element the name of the bound element
/// @param member the name of its declared member
/// @param row the zero-based list index, when the stop concerns one item
/// @param field the declared record field, when the stop concerns one field in the row
public record StopSubject(Name element, Name member, OptionalInt row, Optional<Name> field) {
  /// Requires a nonnegative row for a field.
  ///
  /// @throws NullPointerException when a part is null
  /// @throws IllegalArgumentException when the row is negative or the field has no row
  public StopSubject {
    Objects.requireNonNull(element, "a stop subject needs an element");
    Objects.requireNonNull(member, "a stop subject needs a member");
    Objects.requireNonNull(row, "a stop subject needs its row option");
    Objects.requireNonNull(field, "a stop subject needs its field option");

    if (row.isPresent() && row.getAsInt() < 0) {
      throw new IllegalArgumentException("a stop subject row must be nonnegative");
    }
    if (field.isPresent() && row.isEmpty()) {
      throw new IllegalArgumentException("a stop subject field needs a row");
    }
  }

  /// Names a member without choosing a row or field.
  public StopSubject(Name element, Name member) {
    this(element, member, OptionalInt.empty(), Optional.empty());
  }

  /// Names a row without choosing a field.
  public StopSubject(Name element, Name member, int row) {
    this(element, member, OptionalInt.of(row), Optional.empty());
  }

  /// Names a field in a row.
  public StopSubject(Name element, Name member, int row, Name field) {
    this(element, member, OptionalInt.of(row), Optional.of(field));
  }
}
