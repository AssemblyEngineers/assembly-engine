package org.assemblyengine.extension.api;

import org.assemblyengine.extension.api.space.Box;

/// A read-only view of one record in an element member or assembly setting of type
/// [Member.Type#RECORDS].
///
/// An ordinary field read uses the written value. Scalar fallback reads first match a field by
/// [Member]'s record equality and then use the written value, if present. An omitted field can use
/// its registered default or an inherited setting through the corresponding accessor. A fallback
/// leaves [#has(Name)] unchanged. Fields in settings records are required and support written
/// values only.
///
/// Reading a field of type [Member.Type#ELEMENT] returns a name without checking whether that
/// element exists or waiting for it to lower. Engine-supplied views compare by identity.
public interface RecordValue {
  /// Reads the written integer field, or its declared default if the field is unset.
  ///
  /// @param field a declaration equal to an integer field of this record
  /// @return the written or default integer
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the field is unset and
  ///   has no default
  long integerOrDefault(Member field);

  /// Reads the written exact number field, or its declared default if the field is unset.
  ///
  /// @param field a declaration equal to a number field of this record
  /// @return the written or default exact number in reduced form
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the field is unset and
  ///   has no default
  Rational numberOrDefault(Member field);

  /// Reads the written choice field or its declared default if the field is unset.
  ///
  /// @param field a declaration equal to a choice field of this record
  /// @return the zero-based index of the selected word in the field's choices
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the field is unset and
  ///   has no default
  int choiceOrDefault(Member field);

  /// Returns the written or default choice word for a fixed or socket choice.
  ///
  /// @param field the declaration of the choice
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWordOrDefault(Member field) {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

  /// Reads the written integer field or, if unset, reads the inherited setting with
  /// [Setting#integerOrDefault()].
  ///
  /// @param field a declaration equal to an integer field of this record
  /// @return the written or inherited integer
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the field is unset and
  ///   has no inherited value
  long integerOrSetting(Member field);

  /// Reads the written exact number field or, if unset, reads the inherited setting with
  /// [Setting#numberOrDefault()].
  ///
  /// @param field a declaration equal to a number field of this record
  /// @return the written or inherited exact number in reduced form
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the field is unset and
  ///   has no inherited value
  Rational numberOrSetting(Member field);

  /// Selects the written choice or, if unset, the inherited setting's written or default word.
  ///
  /// @param field a declaration equal to a choice field of this record
  /// @return the zero-based index of the selected word in this field's choices, which can be in a
  ///   different order from the setting's choices
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the field is unset and
  ///   has no inherited value
  int choiceOrSetting(Member field);

  /// Returns the written or inherited choice word for a fixed or socket choice.
  ///
  /// @param field the declaration of the choice
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWordOrSetting(Member field) {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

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

  /// The value of a field of type [Member.Type#NAME], a name local to the element.
  ///
  /// @param field the field's name
  /// @return the name the design wrote
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the member declares no field of that name and type
  /// @throws IllegalStateException when the field is optional and the record leaves it out
  Name name(Name field);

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

  /// Returns the written choice word for a fixed or socket choice.
  ///
  /// @param field the name of the choice
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWord(Name field) {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }
}
