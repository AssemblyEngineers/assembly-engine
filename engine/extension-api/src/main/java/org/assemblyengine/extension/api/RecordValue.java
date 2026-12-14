package org.assemblyengine.extension.api;

import org.assemblyengine.extension.api.space.Box;

/// One record of a member of type [Member.Type#RECORDS], as a lowerer reads it: the value the
/// design gave for each field the member declares. The values are the canonical ones, so a lowerer
/// sees the same record whatever the layout of the design file.
///
/// A field is a required or optional member of type [Member.Type#BOX], [Member.Type#INTEGER],
/// [Member.Type#NUMBER], [Member.Type#RESOURCE_ID], [Member.Type#CHOICE] or [Member.Type#ELEMENT].
/// A record that leaves an optional field out holds no value for it. Every record view provides
/// scalar fallback accessors, including the views given to tools and solvers. Reading an element
/// field gives the name and makes no read of the element: no element is waited for, and its
/// existence is not checked.
///
/// A field's value is never a list, a record or a file, so the view has no method that gives one.
/// The engine gives a lowerer a guarded view that is equal only to itself.
public interface RecordValue {
  /// Reads the written integer field, or its declared default if the field is unset.
  ///
  /// @throws IllegalArgumentException if the record does not declare this integer field, or if
  ///   neither a written value nor a default exists
  long integerOrDefault(Member field);

  /// Reads the written exact number field, or its declared default if the field is unset.
  ///
  /// @throws IllegalArgumentException if the record does not declare this number field, or if
  ///   neither a written value nor a default exists
  Rational numberOrDefault(Member field);

  /// Reads the written choice field or its declared default, as an index from zero.
  ///
  /// @throws IllegalArgumentException if the record does not declare this choice field, or if
  ///   neither a written value nor a default exists
  int choiceOrDefault(Member field);

  /// Reads the written integer field or the value in effect for the setting it inherits.
  ///
  /// @throws IllegalArgumentException for a wrong declaration or when neither value is available
  long integerOrSetting(Member field);

  /// Reads the written exact number field or the value in effect for the setting it inherits.
  ///
  /// @throws IllegalArgumentException for a wrong declaration or when neither value is available
  Rational numberOrSetting(Member field);

  /// Reads the written or inherited choice field as an index in this field's words.
  ///
  /// @throws IllegalArgumentException for a wrong declaration or when neither value is available
  int choiceOrSetting(Member field);

  /// Whether the record holds an optional field.
  ///
  /// @param field the field's name
  /// @return true when the record holds the field, false when it left the field out
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no optional field of that name
  boolean has(Name field);

  /// The value of a field of type [Member.Type#NUMBER].
  ///
  /// @param field the field's name
  /// @return the exact number
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  Rational number(Name field);

  /// The value of a field of type [Member.Type#ELEMENT], the name of an element.
  ///
  /// @param field the field's name
  /// @return the name
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  Name element(Name field);

  /// The value of a field of type [Member.Type#BOX].
  ///
  /// @param field the field's name
  /// @return the box
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  Box box(Name field);

  /// The value of a field of type [Member.Type#INTEGER].
  ///
  /// @param field the field's name
  /// @return the integer
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  long integer(Name field);

  /// The value of a field of type [Member.Type#RESOURCE_ID].
  ///
  /// @param field the field's name
  /// @return the resource id
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  String resourceId(Name field);

  /// The value of a field of type [Member.Type#CHOICE], as the index, from 0, of the word the
  /// design gave in the words the field declares.
  ///
  /// @param field the field's name
  /// @return the index
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  int choice(Name field);
}
