package org.assemblyengine.extension.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A read-only view of an assembly setting. [Element#setting(Name)] looks up a setting in the group
/// registered by the component that owns the element's kind.
///
/// A setting is absent when the assembly has no block for its group or leaves it out of a written
/// block. Ordinary reads of absent settings throw [IllegalStateException]. When the engine builds a
/// plan, an ordinary read of a missing required setting also records a refusal for the element.
///
/// Scalar fallback reads use the written value first and the registered default second. They leave
/// [#has()] unchanged. Engine-supplied views compare by identity.
public interface Setting {
  /// Whether the assembly's block for the group holds the setting.
  ///
  /// @return true when the block holds the setting, and false when it leaves it out or the assembly
  ///   has no block for the group
  /// @throws IllegalArgumentException when the group declares the setting as required, since a
  ///   block that is written holds every required setting
  boolean has();

  /// The value of a setting of type [Member.Type#BOX].
  ///
  /// @return the box
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  Box box();

  /// The value of a setting of type [Member.Type#INTEGER].
  ///
  /// @return the integer
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  long integer();

  /// Reads the written integer or its registered default.
  ///
  /// @return the integer in effect for this assembly
  /// @throws IllegalArgumentException for the wrong type or an unset setting with no default
  long integerOrDefault();

  /// The value of a setting of type [Member.Type#RESOURCE_ID].
  ///
  /// @return the resource id
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  String resourceId();

  /// The positions of a setting of type [Member.Type#POSITIONS], in the order the assembly gave
  /// them.
  ///
  /// @return an unmodifiable list of positions
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  List<Position> positions();

  /// The entries of a setting of type [Member.Type#INTEGERS], in the order the assembly gave them.
  ///
  /// @return an unmodifiable list of the entries
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  List<Long> integers();

  /// The value of a setting of type [Member.Type#CHOICE], as the index, from 0, of the word the
  /// assembly gave in the words the setting declares.
  ///
  /// @return the index
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  int choice();

  /// Returns the written choice word for a fixed or socket choice.
  ///
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWord() {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

  /// Selects the written choice or its registered default.
  ///
  /// @return the zero-based index of the selected word in this setting's declared choices
  /// @throws IllegalArgumentException for the wrong type or an unset setting with no default
  int choiceOrDefault();

  /// Returns the written or default choice word for a fixed or socket choice.
  ///
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWordOrDefault() {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

  /// The value of a setting of type [Member.Type#NUMBER], reduced as [Element#number(Name)] gives
  /// it.
  ///
  /// @return the number
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  Rational number();

  /// Reads the written exact number or its registered default.
  ///
  /// @return the exact number in effect for this assembly, in reduced form
  /// @throws IllegalArgumentException for the wrong type or an unset setting with no default
  Rational numberOrDefault();

  /// The number of records of a setting of type [Member.Type#RECORDS], which is 0 for a list the
  /// assembly left empty.
  ///
  /// @return the number of records
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the assembly gave the setting no value
  int count();

  /// A record of a setting of type [Member.Type#RECORDS], in the order the assembly wrote them.
  ///
  /// @param index the index of the record, from 0
  /// @return a view of the record
  /// @throws IllegalArgumentException when the setting is of another type, or the index is negative
  ///   or not below the count
  /// @throws IllegalStateException when the assembly gave the setting no value, which comes before
  ///   any check of the index
  RecordValue record(int index);
}
