package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.extension.api.Name;

/// Associates a [Stop] with a member of an element in the captured assembly.
///
/// The engine verifies the subject when the solve returns. A declared member or field can be named
/// even if its optional value is absent. A row must exist in the captured list, and a field must be
/// declared for that record list. An invalid subject fails the job.
///
/// @param element the name of the element that declares the member through its kind
/// @param member the declared member to associate with the stop
/// @param row the zero-based list index, or empty for a member-level stop
/// @param field the declared record field, or empty for a stop at the member or row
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

  /// Associates the stop with the whole member.
  ///
  /// @param element the captured element to locate
  /// @param member the member declared by that element's kind
  /// @throws NullPointerException when an argument is null
  public StopSubject(Name element, Name member) {
    this(element, member, OptionalInt.empty(), Optional.empty());
  }

  /// Associates the stop with one item of a list member.
  ///
  /// @param element the captured element that holds the list
  /// @param member the declared list member
  /// @param row the zero-based index of the affected item
  /// @throws NullPointerException when a name is null
  /// @throws IllegalArgumentException when the index is negative
  public StopSubject(Name element, Name member, int row) {
    this(element, member, OptionalInt.of(row), Optional.empty());
  }

  /// Associates the stop with one declared field of a record.
  ///
  /// @param element the captured element that holds the records
  /// @param member the declared records member
  /// @param row the zero-based index of the affected record
  /// @param field the declared field within that record
  /// @throws NullPointerException when a name is null
  /// @throws IllegalArgumentException when the index is negative
  public StopSubject(Name element, Name member, int row, Name field) {
    this(element, member, OptionalInt.of(row), Optional.of(field));
  }
}
