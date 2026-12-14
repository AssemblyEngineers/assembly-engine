package org.assemblyengine.extension.api;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// An element of a site as its kind's lowerer, rules and report contributors read it: its name and
/// the values of the members its kind declares, and what it reads of the elements its element
/// members name.
///
/// A member the kind declares as [Member.Presence#OPTIONAL] may be absent. An ordinary value read
/// of an absent member throws [IllegalStateException]. The scalar fallback accessors are available
/// on every element view, including those given to tools and solvers.
public interface Element {
  /// Reads the written integer, or the kind's declared default if the member is unset.
  ///
  /// @throws IllegalArgumentException if the kind does not declare this integer member, or if
  ///   neither a written value nor a default exists
  long integerOrDefault(Member member);

  /// Reads the written exact number, or the kind's declared default if the member is unset.
  ///
  /// @throws IllegalArgumentException if the kind does not declare this number member, or if
  ///   neither a written value nor a default exists
  Rational numberOrDefault(Member member);

  /// Reads the written choice or the kind's declared default, as an index from zero.
  ///
  /// @throws IllegalArgumentException if the kind does not declare this choice member, or if
  ///   neither a written value nor a default exists
  int choiceOrDefault(Member member);

  /// Reads the written integer or the value in effect for the component setting it inherits.
  ///
  /// @throws IllegalArgumentException for a wrong declaration or when neither value is available
  long integerOrSetting(Member member);

  /// Reads the written exact number or the value in effect for the component setting it inherits.
  ///
  /// @throws IllegalArgumentException for a wrong declaration or when neither value is available
  Rational numberOrSetting(Member member);

  /// Reads the written or inherited choice as an index in this member's words.
  ///
  /// @throws IllegalArgumentException for a wrong declaration or when neither value is available
  int choiceOrSetting(Member member);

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
  /// @return the setting, which the site's block for the group may or may not hold
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the group declares no setting of that name, or the
  ///   component declared no group
  Setting setting(Name setting);

  /// The value of a member of type [Member.Type#ELEMENT]: the name of an element of the site.
  ///
  /// @param member the member's name
  /// @return the element's name
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out, which refuses the element
  Name element(Name member);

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

  /// The bytes of the file a member of type [Member.Type#DATA_FILE] names. Each call gives a new
  /// read-only buffer at position 0 over the bytes the plan read before it lowered, so a change to
  /// the file during the plan changes nothing.
  ///
  /// @param member the member's name
  /// @return a read-only buffer of the file's bytes
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no member of that name and type
  /// @throws IllegalStateException when the design left the member out
  ByteBuffer dataFile(Name member);

  /// The digest of this element's own members: a SHA-256 digest of the text the design gives each
  /// member except the members of type [Member.Type#DATA_FILE], which it leaves out, name, path and
  /// bytes. Comments, layout, the order of the members, the element's name and its kind change
  /// nothing, and it needs no declared read. Each call gives a new read-only buffer at position 0
  /// that holds 32 bytes.
  ///
  /// @return the digest
  ByteBuffer digest();

  /// The digest of the element that an element member names: a SHA-256 digest of the text of the
  /// named element's members and of the bytes of the files its data file members name, which makes
  /// it differ from [#digest()] of the same element. Moving a file to another path changes nothing.
  /// Each call gives a new read-only buffer at position 0 that holds 32 bytes.
  ///
  /// @param member the element member's name
  /// @return the digest
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the kind declares no `Read.OfDigest` through that member
  /// @throws IllegalStateException when the design left the member out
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
