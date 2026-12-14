package org.assemblyengine.extension.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// One setting of the group of the component that registered an element's kind, as the element's
/// lowerer, rules and report contributors read it with [Element#setting(Name)]. It reads as the
/// same-named methods of [Element] read a member, without the name, and holds the value of the
/// site's single `settings` block for the group. The values are the canonical ones, so a component
/// sees the same value whatever the layout or the file of the block.
///
/// A setting the site's block leaves out, or the group has no block for, is absent in ordinary
/// reads. The scalar `OrDefault` methods read the value in effect: the written value first, then
/// the registered default. An ordinary read of an absent setting throws [IllegalStateException] and
/// also refuses the element that needs it if the setting is required.
///
/// The engine gives a component a guarded proxy that is equal only to itself.
public interface Setting {
  /// Whether the site's block for the group holds the setting.
  ///
  /// @return true when the block holds the setting, and false when it leaves it out or the site has
  ///   no block for the group
  /// @throws IllegalArgumentException when the group declares the setting as required, since a
  ///   block that is written holds every required setting
  boolean has();

  /// The value of a setting of type [Member.Type#BOX].
  ///
  /// @return the box
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  Box box();

  /// The value of a setting of type [Member.Type#INTEGER].
  ///
  /// @return the integer
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  long integer();

  /// Reads the written integer or its registered default.
  ///
  /// @throws IllegalArgumentException for the wrong type or an unset setting with no default
  long integerOrDefault();

  /// The value of a setting of type [Member.Type#RESOURCE_ID].
  ///
  /// @return the resource id
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  String resourceId();

  /// The positions of a setting of type [Member.Type#POSITIONS], in the order the site gave them.
  ///
  /// @return an unmodifiable list of positions
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  List<Position> positions();

  /// The entries of a setting of type [Member.Type#INTEGERS], in the order the site gave them.
  ///
  /// @return an unmodifiable list of the entries
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  List<Long> integers();

  /// The value of a setting of type [Member.Type#CHOICE], as the index, from 0, of the word the
  /// site gave in the words the setting declares.
  ///
  /// @return the index
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  int choice();

  /// Reads the written choice or its registered default, as a zero-based word index.
  ///
  /// @throws IllegalArgumentException for the wrong type or an unset setting with no default
  int choiceOrDefault();

  /// The value of a setting of type [Member.Type#NUMBER], reduced as [Element#number(Name)] gives
  /// it.
  ///
  /// @return the number
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  Rational number();

  /// Reads the written exact number or its registered default.
  ///
  /// @throws IllegalArgumentException for the wrong type or an unset setting with no default
  Rational numberOrDefault();

  /// The number of records of a setting of type [Member.Type#RECORDS], which is 0 for a list the
  /// site left empty.
  ///
  /// @return the number of records
  /// @throws IllegalArgumentException when the setting is of another type
  /// @throws IllegalStateException when the site gave the setting no value
  int count();

  /// A record of a setting of type [Member.Type#RECORDS], in the order the site wrote them.
  ///
  /// @param index the index of the record, from 0
  /// @return a view of the record
  /// @throws IllegalArgumentException when the setting is of another type, or the index is negative
  ///   or not below the count
  /// @throws IllegalStateException when the site gave the setting no value, which comes before any
  ///   check of the index
  RecordValue record(int index);
}
