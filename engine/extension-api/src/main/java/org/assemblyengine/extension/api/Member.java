package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;

/// A member an element kind's elements hold, by its name, the type of its value, whether a design
/// may leave it out and, for a choice, the words it takes and, for a list of records, the fields of
/// each record. A feature an element kind publishes is declared the same way, and must be required.
///
/// An absent optional member has no value in the design. A kind that states a default for a number,
/// an integer or a choice, with [MemberPresentation], reads the member through
/// [Element#integerOrDefault(Member)] and its siblings to get that default, so the editor and all
/// extension callers read it from one declaration.
///
/// @param name the member's name
/// @param type the type of the member's value
/// @param presence whether every element must hold the member
/// @param choices the words a member of type [Type#CHOICE] takes, in the order declared, and none
///   for a member of another type
/// @param fields the fields of each record of a member of type [Type#RECORDS], in the order
///   declared, and none for a member of another type
/// @param dataFileKind whether a data file holds raw or solved data
/// @param peerArea whether this box describes an area visible to peer solvers
public record Member(
    Name name,
    Type type,
    Presence presence,
    List<String> choices,
    List<Member> fields,
    DataFileKind dataFileKind,
    boolean peerArea) {
  /// The interpretation of a data file member.
  public enum DataFileKind {
    /// The file is read as supplied.
    RAW,
    /// The file contains a captured solve and its context.
    SOLVED
  }

  /// The type of a member's value, as a design file spells it.
  public enum Type {
    /// A box: a record of a `min` and a `max`.
    BOX,
    /// An integer in the signed 64-bit range.
    INTEGER,
    /// A string holding a resource id.
    RESOURCE_ID,
    /// A string holding the name of an element of the site, which a read of the element kind is of.
    ELEMENT,
    /// A string holding the path of a file under the site's `data/` directory, whose bytes the
    /// element's lowerer reads.
    DATA_FILE,
    /// An ordered list of positions.
    POSITIONS,
    /// A string that is one of a few words the member declares, which a lowerer reads as the index
    /// of the word.
    CHOICE,
    /// A list of records, each holding the fields the member declares. A field is a member of type
    /// [Type#BOX], [Type#INTEGER], [Type#NUMBER], [Type#RESOURCE_ID], [Type#CHOICE] or
    /// [Type#ELEMENT], required or optional, and a lowerer reads a record through
    /// [Element#record(Name, int)].
    RECORDS,
    /// An exact number a design writes as an integer, a decimal such as `6.25` or a fraction such
    /// as `1/6`, which a lowerer reads as a [Rational].
    NUMBER,
    /// A list of strings, each the name of an element of the site. A read of the element kind is of
    /// each of those elements, at the index of its name.
    ELEMENTS,
    /// A list of integers, each in the signed 64-bit range, which may be empty and may repeat an
    /// integer. A lowerer reads it through [Element#integers(Name)].
    INTEGERS
  }

  /// Whether a design must give a member.
  public enum Presence {
    /// Every element of the kind holds the member.
    REQUIRED,
    /// An element of the kind may leave the member out, and a lowerer tests [Element#has(Name)]
    /// before it reads one.
    OPTIONAL
  }

  /// Checks the parts and copies the choices and the fields.
  ///
  /// @throws NullPointerException when a part, a choice or a field is null
  /// @throws IllegalArgumentException when the type is not [Type#CHOICE] and the choices are not
  ///   empty, solved data is not an optional data file, or the peer-area role is on a non-box
  ///   member
  public Member {
    Objects.requireNonNull(name, "a member needs a name");
    Objects.requireNonNull(type, "a member needs a type");
    Objects.requireNonNull(presence, "a member needs a presence");
    Objects.requireNonNull(dataFileKind, "a member needs a data file kind");
    choices = List.copyOf(Objects.requireNonNull(choices, "a member needs its choices"));
    fields = List.copyOf(Objects.requireNonNull(fields, "a member needs its fields"));
    if (type != Type.CHOICE && !choices.isEmpty()) {
      throw new IllegalArgumentException("only a member of type CHOICE has choices");
    }
    if (type != Type.RECORDS && !fields.isEmpty()) {
      throw new IllegalArgumentException("only a member of type RECORDS has fields");
    }
    if (dataFileKind == DataFileKind.SOLVED
        && (type != Type.DATA_FILE || presence != Presence.OPTIONAL)) {
      throw new IllegalArgumentException("solved data must be an optional DATA_FILE member");
    }
    if (peerArea && type != Type.BOX) {
      throw new IllegalArgumentException("only a member of type BOX can declare a peer area");
    }
  }

  /// Attaches display facts to this member for registration with its kind.
  public MemberPresentation.Declaration withPresentation(MemberPresentation facts) {
    return new MemberPresentation.Declaration(this, facts, List.of());
  }

  /// A member with no peer-area role, retaining the existing constructor descriptor.
  public Member(
      Name name,
      Type type,
      Presence presence,
      List<String> choices,
      List<Member> fields,
      DataFileKind dataFileKind) {
    this(name, type, presence, choices, fields, dataFileKind, false);
  }

  /// A raw member with the given fields, retaining the original constructor descriptor.
  public Member(
      Name name, Type type, Presence presence, List<String> choices, List<Member> fields) {
    this(name, type, presence, choices, fields, DataFileKind.RAW);
  }

  /// A member with no fields. A component built against level `0.5.3` links to this constructor by
  /// its descriptor.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @param presence whether every element must hold the member
  /// @param choices the words a member of type [Type#CHOICE] takes, in the order declared
  /// @throws NullPointerException when the name, the type, the presence or the choices are null, or
  ///   a choice is
  /// @throws IllegalArgumentException when the type is not [Type#CHOICE] and the choices are not
  ///   empty
  public Member(Name name, Type type, Presence presence, List<String> choices) {
    this(name, type, presence, choices, List.of());
  }

  /// A required member with no choices and no fields.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @throws NullPointerException when the name or the type is null
  public Member(Name name, Type type) {
    this(name, type, Presence.REQUIRED, List.of(), List.of());
  }

  /// A required member with no choices and no fields, as [#Member(Name, Type)] makes it.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @return the member
  /// @throws NullPointerException when the name or the type is null
  public static Member required(Name name, Type type) {
    return new Member(name, type);
  }

  /// A member a design may leave out, with no choices and no fields.
  ///
  /// @param name the member's name
  /// @param type the type of the member's value
  /// @return the member
  /// @throws NullPointerException when the name or the type is null
  public static Member optional(Name name, Type type) {
    return new Member(name, type, Presence.OPTIONAL, List.of(), List.of());
  }

  /// The member it is given, made one a design may leave out.
  ///
  /// @param member the member
  /// @return a member equal to it in all but its presence
  /// @throws NullPointerException when the member is null
  public static Member optional(Member member) {
    Objects.requireNonNull(member, "a member needs a member to make optional");
    return new Member(
        member.name,
        member.type,
        Presence.OPTIONAL,
        member.choices,
        member.fields,
        member.dataFileKind,
        member.peerArea);
  }

  /// A required box visible to peer solvers, as a member or a record field.
  public static Member peerArea(Name name) {
    return new Member(
        name, Type.BOX, Presence.REQUIRED, List.of(), List.of(), DataFileKind.RAW, true);
  }

  /// An optional data file whose contents are a captured solve and its context.
  public static Member solvedDataFile(Name name) {
    return new Member(
        name, Type.DATA_FILE, Presence.OPTIONAL, List.of(), List.of(), DataFileKind.SOLVED);
  }

  /// A required member of type [Type#CHOICE], whose value is one of the words given.
  ///
  /// @param name the member's name
  /// @param values the words it takes, in the order they are declared
  /// @return the member
  /// @throws NullPointerException when the name or the values are null, or a value is
  public static Member choice(Name name, String... values) {
    Objects.requireNonNull(values, "a choice needs its values");
    return new Member(name, Type.CHOICE, Presence.REQUIRED, List.of(values), List.of());
  }

  /// A required member of type [Type#RECORDS], whose value is a list of records that each hold the
  /// fields given. A field is a member of type [Type#BOX], [Type#INTEGER], [Type#NUMBER],
  /// [Type#RESOURCE_ID], [Type#CHOICE] or [Type#ELEMENT], made optional with [#optional(Member)];
  /// the registry refuses any other.
  ///
  /// @param name the member's name
  /// @param fields the fields of each record, in the order they are declared
  /// @return the member
  /// @throws NullPointerException when the name or the fields are null, or a field is
  public static Member records(Name name, Member... fields) {
    Objects.requireNonNull(fields, "a records member needs its fields");
    return new Member(name, Type.RECORDS, Presence.REQUIRED, List.of(), List.of(fields));
  }

  /// A required member of type [Type#NUMBER].
  ///
  /// @param name the member's name
  /// @return the member
  /// @throws NullPointerException when the name is null
  public static Member number(Name name) {
    return new Member(name, Type.NUMBER);
  }

  /// A required member of type [Type#ELEMENTS], whose value is a list of the names of elements.
  ///
  /// @param name the member's name
  /// @return the member
  /// @throws NullPointerException when the name is null
  public static Member elements(Name name) {
    return new Member(name, Type.ELEMENTS);
  }

  /// A required member of type [Type#INTEGERS], whose value is a list of integers.
  ///
  /// @param name the member's name
  /// @return the member
  /// @throws NullPointerException when the name is null
  public static Member integers(Name name) {
    return new Member(name, Type.INTEGERS);
  }
}
