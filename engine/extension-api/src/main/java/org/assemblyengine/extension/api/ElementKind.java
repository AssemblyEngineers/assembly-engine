package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;

/// An element kind as a component registers it with [Registry#elementKind]: its name, the members
/// its elements hold, the features each of them publishes, the reads its lowerer makes of other
/// elements, and the lowerer that turns each of its elements into forms.
///
/// The record checks only what each part holds on its own. How the parts agree with each other,
/// such as two members of one name, is the registry's to check, and a kind it refuses is a finding
/// of the load.
///
/// @param name the element kind's name, the block type a design file writes
/// @param members the members each element of the kind holds, in order
/// @param features the features each element of the kind publishes, each a required member that is
///   no choice
/// @param reads what the kind's lowerer reads, each of the element that one of its members of type
///   [Member.Type#ELEMENT] names, or of each element that one of its members of type
///   [Member.Type#ELEMENTS] names
/// @param lowerer what lowers each element of the kind
/// @param presentation the optional presentation of writable members and fields
public record ElementKind(
    Name name,
    List<Member> members,
    List<Member> features,
    List<Read> reads,
    Lowerer lowerer,
    MemberPresentation.Kind presentation) {
  // What lowers an element of a kind registered by its name alone. A component cannot write this
  // lambda itself, since the classes it may name build no lambda.
  private static final Lowerer NO_FORMS = _ -> List.of();

  /// The lowerer of a kind declared data-only, which the engine never calls. It is the only lowerer
  /// that makes `dataOnly()` true, and only `dataOnly` hands it to a kind, so a kind is data-only
  /// by the call that declares it and by nothing else.
  private enum DataOnlyLowerer implements Lowerer {
    INSTANCE;

    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }

  /// Checks the parts and copies the lists.
  ///
  /// @throws NullPointerException when the name, a list, an element of a list or the lowerer is
  ///   null
  public ElementKind {
    Objects.requireNonNull(name, "an element kind needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "an element kind needs its members"));
    features = List.copyOf(Objects.requireNonNull(features, "an element kind needs its features"));
    reads = List.copyOf(Objects.requireNonNull(reads, "an element kind needs its reads"));
    Objects.requireNonNull(lowerer, "an element kind needs a lowerer");
    Objects.requireNonNull(presentation, "kind presentation");
  }

  /// A kind with no presentation groups, retaining the existing constructor descriptor.
  public ElementKind(
      Name name, List<Member> members, List<Member> features, List<Read> reads, Lowerer lowerer) {
    this(
        name, members, features, reads, lowerer, new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Copies this kind with presentation attached to its writable declarations.
  public ElementKind withPresentation(MemberPresentation.Kind facts) {
    return new ElementKind(name, members, features, reads, lowerer, facts);
  }

  /// An element kind with no members, features or reads, whose lowerer gives no forms: a block type
  /// that sets no cell.
  ///
  /// @param name the element kind's name
  /// @throws NullPointerException when the name is null
  public ElementKind(Name name) {
    this(name, List.of(), List.of(), List.of(), NO_FORMS);
  }

  /// An element kind whose elements hold design data and never set a cell, such as the geometry
  /// other elements fit to. It has no features and no reads, since a lowerer publishes the one and
  /// makes the other. The engine gives each of its elements no forms without calling any code, and
  /// gives it no finding for writing nothing.
  ///
  /// @param name the element kind's name
  /// @param members the members each element of the kind holds, in order
  /// @return the kind, for which [#dataOnly()] is true
  /// @throws NullPointerException when the name, the list or an element of it is null
  public static ElementKind dataOnly(Name name, List<Member> members) {
    return new ElementKind(name, members, List.of(), List.of(), DataOnlyLowerer.INSTANCE);
  }

  /// Whether the lowerer of the kind is the one [#dataOnly(Name, List)] gives, which gives no forms
  /// and is never called. A kind made by a constructor from the components of a data-only kind is
  /// equal to it and is data-only too, while one with any other lowerer, even one that gives no
  /// forms, is not.
  ///
  /// @return true for a data-only kind
  public boolean dataOnly() {
    return lowerer == DataOnlyLowerer.INSTANCE;
  }
}
