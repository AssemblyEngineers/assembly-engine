package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;

/// The declaration of an element kind for [Registry#elementKind(ElementKind)].
///
/// A lowerer turns written members into forms and publishes each declared feature once. A feature
/// must be required and use a type supported by [org.assemblyengine.extension.api.read.Value]. The
/// registry checks unique names within the member and feature lists, valid reads and member shapes.
/// It checks presentation after the component has registered its settings.
///
/// @param name the element kind's name, the block type a design file writes
/// @param members writable declarations in declaration order
/// @param features output declarations for each element of the kind
/// @param reads declared reads through members of type [Member.Type#ELEMENT] or
///   [Member.Type#ELEMENTS]
/// @param lowerer the operation that turns an element into forms
/// @param presentation metadata for writable members and their fields, with ordered display groups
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

  /// Takes unmodifiable copies of the declaration lists in the supplied order.
  ///
  /// @throws NullPointerException if any argument or list entry is null
  public ElementKind {
    Objects.requireNonNull(name, "an element kind needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "an element kind needs its members"));
    features = List.copyOf(Objects.requireNonNull(features, "an element kind needs its features"));
    reads = List.copyOf(Objects.requireNonNull(reads, "an element kind needs its reads"));
    Objects.requireNonNull(lowerer, "an element kind needs a lowerer");
    Objects.requireNonNull(presentation, "kind presentation");
  }

  /// Declares a kind with no presentation facts or display groups.
  ///
  /// @param name the block type used in a design file
  /// @param members writable declarations in declaration order
  /// @param features required declarations for values the lowerer publishes
  /// @param reads declared reads through the kind's element references
  /// @param lowerer the operation that turns an element into forms
  /// @throws NullPointerException if any argument or list entry is null
  public ElementKind(
      Name name, List<Member> members, List<Member> features, List<Read> reads, Lowerer lowerer) {
    this(
        name, members, features, reads, lowerer, new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Replaces the kind's presentation.
  ///
  /// @param facts presentation for members and fields that this kind declares
  /// @return a kind with the same declarations, reads and lowerer and the supplied presentation
  /// @throws NullPointerException if the presentation is null
  public ElementKind withPresentation(MemberPresentation.Kind facts) {
    return new ElementKind(name, members, features, reads, lowerer, facts);
  }

  /// Declares a block type with no members, features or reads and a lowerer that returns no forms.
  ///
  /// @param name the element kind's name
  /// @throws NullPointerException when the name is null
  public ElementKind(Name name) {
    this(name, List.of(), List.of(), List.of(), NO_FORMS);
  }

  /// Declares a kind that holds design data, such as geometry for another element to read. Its
  /// elements produce no forms, features or cells. The engine skips the lowerer and accepts that
  /// the element writes no cells.
  ///
  /// @param name the element kind's name
  /// @param members the members each element of the kind holds, in order
  /// @return the kind, for which [#dataOnly()] is true
  /// @throws NullPointerException when the name, the list or an element of it is null
  public static ElementKind dataOnly(Name name, List<Member> members) {
    return new ElementKind(name, members, List.of(), List.of(), DataOnlyLowerer.INSTANCE);
  }

  /// Identifies a kind whose lowerer the engine skips.
  ///
  /// @return true if the kind uses the lowerer supplied by [#dataOnly(Name, List)]
  public boolean dataOnly() {
    return lowerer == DataOnlyLowerer.INSTANCE;
  }
}
