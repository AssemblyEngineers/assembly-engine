package org.assemblyengine.extension.api;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A read-only view of an assembly element, its declared members and its component's settings.
/// Declared reads also give access to named elements' results when available.
///
/// A member the kind declares as [Member.Presence#OPTIONAL] may be absent. An ordinary value read
/// of an absent member throws [IllegalStateException]. Fallback reads match the supplied [Member]
/// by record equality, check its type, then look for a written value before consulting the
/// registered default or inherited setting. A fallback leaves [#has(Name)] unchanged.
///
/// An element that leaves out a member with a default element or data file names that element or
/// file. The reads the kind declares through the member are of the default element, and the digests
/// are those the element would have with the default written out.
public interface Element {
  /// Reads the written integer, or the kind's declared default if the member is unset.
  ///
  /// @param member a declaration equal to an integer member of this kind
  /// @return the written integer or the registered integer default
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no default
  long integerOrDefault(Member member);

  /// Reads the written exact number, or the kind's declared default if the member is unset.
  ///
  /// @param member a declaration equal to a number member of this kind
  /// @return the written or default exact number in reduced form
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no default
  Rational numberOrDefault(Member member);

  /// Reads the written choice or the kind's declared default if the member is unset.
  ///
  /// @param member a declaration equal to a choice member of this kind
  /// @return the zero-based index of the selected word in the member's choices
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no default
  int choiceOrDefault(Member member);

  /// Returns the written or default choice word for a fixed or socket choice.
  ///
  /// @param member the declaration of the choice
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWordOrDefault(Member member) {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

  /// Reads the written integer or, if unset, reads the inherited setting with
  /// [Setting#integerOrDefault()].
  ///
  /// @param member a declaration equal to an integer member of this kind
  /// @return the written or inherited integer
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no inherited value
  long integerOrSetting(Member member);

  /// Reads the written exact number or, if unset, reads the inherited setting with
  /// [Setting#numberOrDefault()].
  ///
  /// @param member a declaration equal to a number member of this kind
  /// @return the written or inherited exact number in reduced form
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no inherited value
  Rational numberOrSetting(Member member);

  /// Selects the written choice or, if unset, the inherited setting's written or default word.
  ///
  /// @param member a declaration equal to a choice member of this kind
  /// @return the zero-based index of the selected word in this member's choices, which can be in a
  ///   different order from the setting's choices
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no inherited value
  int choiceOrSetting(Member member);

  /// Returns the written or inherited choice word for a fixed or socket choice.
  ///
  /// @param member the declaration of the choice
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWordOrSetting(Member member) {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

  /// Reads the name a member of type [Member.Type#ELEMENT] holds, or the kind's default element if
  /// the member is unset.
  ///
  /// A component that calls this declares extension API 0.5.24 or later.
  ///
  /// @param member a declaration equal to an element member of this kind
  /// @return the written name or the default's
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no default
  Name elementOrDefault(Member member);

  /// Reads the bytes of a data file member, as [#dataFile(Name)] gives them, or those of the kind's
  /// default file if the member is unset.
  ///
  /// A component that calls this declares extension API 0.5.24 or later.
  ///
  /// @param member a declaration equal to a data file member of this kind
  /// @return a read-only buffer over the bytes, with its own cursor at position zero
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match, or the member is unset and
  ///   has no default
  /// @throws IllegalStateException when a solver or tool holds a solved file that is not valid
  ByteBuffer dataFileOrDefault(Member member);

  /// The kit that a member declared with [Member#kitFile(Name)] names, or the kit of the kind's
  /// default file if the member is unset.
  ///
  /// A component that calls this declares extension API 0.5.24 or later.
  ///
  /// @param member a declaration equal to a member of this kind that names a kit
  /// @return the kit
  /// @throws NullPointerException if the declaration is null
  /// @throws IllegalArgumentException if the declaration fails to match or names no kit, or the
  ///   member is unset and has no default
  Kit kitOrDefault(Member member);

  /// The element's name, the block's second name.
  ///
  /// @return the name
  Name name();

  /// Whether the design gave a member the kind declares as optional.
  ///
  /// @param member the member's name
  /// @return true when the element holds the member, and false when the design left it out
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name, or declares it
  ///   as required
  boolean has(Name member);

  /// The value of a member of type [Member.Type#BOX].
  ///
  /// @param member the member's name
  /// @return the box
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  Box box(Name member);

  /// The value of a member of type [Member.Type#INTEGER].
  ///
  /// @param member the member's name
  /// @return the integer
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  long integer(Name member);

  /// The positions of a member, in the order given by the design.
  ///
  /// @param member the member's name
  /// @return an unmodifiable list of positions
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  List<Position> positions(Name member);

  /// The entries of a member of type [Member.Type#INTEGERS], in the order given by the design and
  /// with any repetitions, and an empty list for an empty list.
  ///
  /// @param member the member's name
  /// @return an unmodifiable list of the entries
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  List<Long> integers(Name member);

  /// The value of a member of type [Member.Type#RESOURCE_ID].
  ///
  /// @param member the member's name
  /// @return the resource id
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  String resourceId(Name member);

  /// The value of a member of type [Member.Type#CHOICE], as the index, from 0, of the word the
  /// design gave in the words the member declares.
  ///
  /// @param member the member's name
  /// @return the index
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  int choice(Name member);

  /// Returns the written choice word for a fixed or socket choice.
  ///
  /// @param member the name of the choice
  /// @return the selected word
  /// @since 0.5.41
  default Name choiceWord(Name member) {
    throw new UnsupportedOperationException("this view does not supply choice words");
  }

  /// The number of items of a member of type [Member.Type#RECORDS] or [Member.Type#ELEMENTS], which
  /// is 0 for a list the design left empty.
  ///
  /// @param member the member's name
  /// @return the number of items
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and a type that
  ///   has a count
  /// @throws IllegalStateException when the design left the member out, which for a member of type
  ///   [Member.Type#ELEMENTS] refuses the element
  int count(Name member);

  /// A record of a member of type [Member.Type#RECORDS], in the order the design wrote them.
  ///
  /// @param member the member's name
  /// @param index the index of the record, from 0
  /// @return a view of the record
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type, or
  ///   the index is negative or not below the count
  /// @throws IllegalStateException when the design left the member out, which comes before any
  ///   check of the index
  RecordValue record(Name member, int index);

  /// The value of a member of type [Member.Type#NUMBER], reduced: an integer as itself over 1, a
  /// decimal as its digits over a power of ten and a fraction as written, so equal values give
  /// equal results however the design spells them.
  ///
  /// @param member the member's name
  /// @return the number
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  Rational number(Name member);

  /// A setting of the group of settings that the component which registered the element's kind
  /// declared. A component reads its own group and no other.
  ///
  /// @param setting the setting's name
  /// @return the setting, which the assembly's block for the group may or may not hold
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the group declares no setting of that name, or the
  ///   component declared no group
  Setting setting(Name setting);

  /// The value of a member of type [Member.Type#ELEMENT]: the name of an element of the assembly.
  ///
  /// @param member the member's name
  /// @return the element's name
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  Name element(Name member);

  /// The value of a member of type [Member.Type#NAME]: a name local to this element.
  ///
  /// @param member the member's name
  /// @return the name the design wrote
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  Name name(Name member);

  /// A name of a member of type [Member.Type#ELEMENTS], in the order the design wrote them.
  ///
  /// @param member the member's name
  /// @param index the index of the name, from 0
  /// @return the element's name
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type, or
  ///   the index is negative or not below the count
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  ///   and comes before any check of the index
  Name element(Name member, int index);

  /// Reads the captured bytes of a [Member.Type#DATA_FILE] member. The data file kind determines
  /// whether the result holds the entire file ([Member.DataFileKind#RAW] and
  /// [Member.DataFileKind#KIT]) or the solve payload ([Member.DataFileKind#SOLVED]). Each call
  /// starts with its own cursor at position zero.
  ///
  /// @param member the member's name
  /// @return a read-only buffer over the captured bytes for this member
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out, or when a solver or tool
  ///   holds a solved file that is not valid
  ByteBuffer dataFile(Name member);

  /// The SHA-256 digest of exactly the bytes that [#dataFile(Name)] gives for the member: the whole
  /// file for a member of kind [Member.DataFileKind#RAW] or [Member.DataFileKind#KIT], and the
  /// solve payload for one of kind [Member.DataFileKind#SOLVED]. The path of the file and the
  /// element's other members, name and kind change nothing, and it needs no declared read, since
  /// the file is the element's own. Each call gives a new read-only buffer at position 0 that holds
  /// 32 bytes.
  ///
  /// A lowerer, a rule, a report contributor and a solver that are given one element over one
  /// capture of the world read the same digest. A solver can therefore save the digest of a file it
  /// read in its solve payload, and the lowerer can compare the two and refuse with
  /// `stale_solution` once the file has changed. A lowerer compares them byte by byte, with `get`
  /// and `remaining`.
  ///
  /// For a member the element leaves out, this is the digest of the default file, which
  /// [#dataFileOrDefault(Member)] gives.
  ///
  /// A component that calls this declares extension API 0.5.24 or later.
  ///
  /// @param member the member's name
  /// @return the digest
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left out a member that has no default, or when a
  ///   solver or tool holds a solved file that is not valid
  ByteBuffer dataFileDigest(Name member);

  /// The kit that a member declared with [Member#kitFile(Name)] names.
  ///
  /// A lowerer, a rule, a report contributor, a solver and a tool that are given one element over
  /// one capture of the world get the same kit. None of them runs over a kit with a finding, since
  /// it refuses the world: nothing is lowered, no solver starts and no tool begins.
  ///
  /// A component that calls this declares extension API 0.5.24 or later.
  ///
  /// @param member the member's name
  /// @return the kit
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name that names a
  ///   kit
  /// @throws IllegalStateException when the design left the member out
  Kit kit(Name member);

  /// The digest of this element's own members: a SHA-256 digest of the text the design gives each
  /// member except the members of type [Member.Type#DATA_FILE], which it leaves out, name, path and
  /// bytes. Comments, layout, the order of the members, the element's name and its kind change
  /// nothing, and it needs no declared read. A default element counts as if the design had written
  /// it, so the digest covers its name. Each call gives a new read-only buffer at position 0 that
  /// holds 32 bytes.
  ///
  /// @return the digest
  ByteBuffer digest();

  /// The digest of the element that an element member names: a SHA-256 digest of the text of the
  /// named element's members and of the bytes of the files its data file members name, which makes
  /// it differ from [#digest()] of the same element. Moving a file to another path changes nothing.
  /// The named element's default elements and files count as if its design had written them. A
  /// member this element leaves out reads its default element. Each call gives a new read-only
  /// buffer at position 0 that holds 32 bytes.
  ///
  /// @param member the element member's name
  /// @return the digest
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfDigest` through that member
  /// @throws IllegalStateException when the design left out a member that has no default
  ByteBuffer digestOf(Name member);

  /// The digest of the element that the name at an index of a member that holds a list of names
  /// names, as [#digestOf(Name)] gives for a member that holds one name.
  ///
  /// @param member the element member's name
  /// @param index the index of the name, from 0
  /// @return the digest
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfDigest` through that
  ///   member, the member holds one name and not a list, or the index is negative or not below the
  ///   number of names
  /// @throws IllegalStateException when the design left the member out, which comes before any
  ///   check of the index
  ByteBuffer digestOf(Name member, int index);

  /// The value of a feature that the element an element member names published.
  ///
  /// @param member the element member's name
  /// @param feature the feature's name
  /// @return the value its lowerer gave the feature
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfFeature` of that feature
  ///   through that member, or the member is of type [Member.Type#ELEMENTS]
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  Value feature(Name member, Name feature);

  /// The value of a feature that the element at an index of a member of type [Member.Type#ELEMENTS]
  /// published.
  ///
  /// @param member the element list's name
  /// @param index the index of the name, from 0
  /// @param feature the feature's name
  /// @return the value its lowerer gave the feature
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfFeature` of that feature
  ///   through that member, the member is not of type [Member.Type#ELEMENTS], or the index is
  ///   negative or not below the count
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  ///   and comes before any check of the index
  Value feature(Name member, int index, Name feature);

  /// The cells that the element an element member names sets under a role, before the composition
  /// across elements.
  ///
  /// @param member the element member's name
  /// @param role the role's name
  /// @return the facet
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfFacet` of that role through
  ///   that member, or the member is of type [Member.Type#ELEMENTS]
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  Facet facet(Name member, RoleName role);

  /// The cells that the element at an index of a member of type [Member.Type#ELEMENTS] sets under a
  /// role, before the composition across elements.
  ///
  /// @param member the element list's name
  /// @param index the index of the name, from 0
  /// @param role the role's name
  /// @return the facet
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfFacet` of that role through
  ///   that member, the member is not of type [Member.Type#ELEMENTS], or the index is negative or
  ///   not below the count
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  ///   and comes before any check of the index
  Facet facet(Name member, int index, RoleName role);

  /// The cells that the composition across elements awards the element an element member names
  /// under a role, among the elements that do not read composed facets themselves. The facet is
  /// empty, never null, when the composition awards the element no cell under the role.
  ///
  /// @param member the element member's name
  /// @param role the role's name
  /// @return the facet
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfComposedFacet` of that role
  ///   through that member, or the member is of type [Member.Type#ELEMENTS]
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  Facet composedFacet(Name member, RoleName role);

  /// The cells that the composition across elements awards the element at an index of a member of
  /// type [Member.Type#ELEMENTS] under a role, among the elements that do not read composed facets
  /// themselves. The facet is empty, never null, when the composition awards the element no cell
  /// under the role.
  ///
  /// @param member the element list's name
  /// @param index the index of the name, from 0
  /// @param role the role's name
  /// @return the facet
  /// @throws NullPointerException when either name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfComposedFacet` of that role
  ///   through that member, the member is not of type [Member.Type#ELEMENTS], or the index is
  ///   negative or not below the count
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  ///   and comes before any check of the index
  Facet composedFacet(Name member, int index, RoleName role);
}
