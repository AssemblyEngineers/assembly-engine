package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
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
/// @param aspects explicit claims, in declaration order, requiring extension API 0.5.32
/// @param values solved value questions and publications, requiring extension API 0.5.35
public record ElementKind(
    Name name,
    List<Member> members,
    List<Member> features,
    List<Read> reads,
    Lowerer lowerer,
    MemberPresentation.Kind presentation,
    List<Aspect.Id> aspects,
    ValueDeclarations values) {
  /// Declares a kind with aspect claims and no solved value questions or publications.
  ///
  /// @param name the element kind's name
  /// @param members writable declarations in declaration order
  /// @param features required declarations for values the lowerer publishes
  /// @param reads declared reads through the kind's element references
  /// @param lowerer the operation that turns an element into forms
  /// @param presentation metadata for the kind's writable members and fields
  /// @param aspects explicit claims in declaration order
  /// @since 0.5.32
  public ElementKind(
      Name name,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowerer lowerer,
      MemberPresentation.Kind presentation,
      List<Aspect.Id> aspects) {
    this(name, members, features, reads, lowerer, presentation, aspects, ValueDeclarations.none());
  }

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

  /// Carries the promise through a change of presentation or a reconstruction from the record's
  /// components. The engine checks the forms after taking its own copy.
  private record NoCellsLowerer(Lowerer delegate) implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      return delegate.lower(element);
    }
  }

  /// Takes unmodifiable copies of the declaration lists in the supplied order.
  ///
  /// @throws NullPointerException if any argument or list entry is null
  /// @throws IllegalArgumentException if a lowerer from [#noCells] is paired with features
  /// @since 0.5.35
  public ElementKind {
    Objects.requireNonNull(name, "an element kind needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "an element kind needs its members"));
    features = List.copyOf(Objects.requireNonNull(features, "an element kind needs its features"));
    reads = List.copyOf(Objects.requireNonNull(reads, "an element kind needs its reads"));
    Objects.requireNonNull(lowerer, "an element kind needs a lowerer");
    Objects.requireNonNull(presentation, "kind presentation");
    aspects = List.copyOf(aspects);
    Objects.requireNonNull(values, "published values");
    if (lowerer instanceof NoCellsLowerer && !features.isEmpty()) {
      throw new IllegalArgumentException("a kind that gives no forms cannot publish features");
    }
  }

  /// Declares a kind with presentation and no aspect claims.
  ///
  /// @param name the block type used in a design file
  /// @param members writable declarations in declaration order
  /// @param features required declarations for values the lowerer publishes
  /// @param reads declared reads through the kind's element references
  /// @param lowerer the operation that turns an element into forms
  /// @param presentation metadata for the kind's writable members and fields
  public ElementKind(
      Name name,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowerer lowerer,
      MemberPresentation.Kind presentation) {
    this(name, members, features, reads, lowerer, presentation, List.of());
  }

  /// Declares a kind with no presentation facts or display groups.
  ///
  /// @param name the block type used in a design file
  /// @param members writable declarations in declaration order
  /// @param features required declarations for values the lowerer publishes
  /// @param reads declared reads through the kind's element references
  /// @param lowerer the operation that turns an element into forms
  /// @throws NullPointerException if any argument or list entry is null
  /// @throws IllegalArgumentException if a lowerer from [#noCells] is paired with features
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
    return new ElementKind(name, members, features, reads, lowerer, facts, aspects, values);
  }

  /// Replaces the kind's claims. The registry checks its top-level writable members against each
  /// definition. Claims guarantee declarations and types, leaving the reader to check presence,
  /// values and relationships between fields. Requires extension API 0.5.32.
  ///
  /// @param ids aspects defined by this component or a direct requirement
  /// @return the kind with the supplied claims in order
  /// @throws NullPointerException if the array or any id is null
  public ElementKind withAspects(Aspect.Id... ids) {
    return new ElementKind(
        name, members, features, reads, lowerer, presentation, List.of(ids), values);
  }

  /// Declares which values a solver can publish and read on this kind. Requires extension API
  /// 0.5.35.
  ///
  /// @param declarations the publications, reads and values-only reference members
  /// @return the kind with these declarations
  /// @since 0.5.35
  public ElementKind withValues(ValueDeclarations declarations) {
    return new ElementKind(
        name, members, features, reads, lowerer, presentation, aspects, declarations);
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

  /// Declares a kind that checks an element and sets no cells. The engine calls its lowerer with
  /// the declared reads, just as for an ordinary kind. A successful lowerer must return an empty
  /// list. The engine refuses a nonempty result and gives no warning for a successful empty one. A
  /// component that uses this declaration requires extension API 0.5.28 or later.
  ///
  /// @param name the block type used in a design file
  /// @param members writable declarations in declaration order
  /// @param reads declared reads through the kind's element references
  /// @param lowerer the check, which may refuse the element
  /// @return the kind, which publishes no features and requires an empty list of forms
  /// @throws NullPointerException if any argument or list entry is null
  /// @throws IllegalArgumentException if given the lowerer of a data-only kind
  public static ElementKind noCells(
      Name name, List<Member> members, List<Read> reads, Lowerer lowerer) {
    Objects.requireNonNull(lowerer, "a kind that sets no cells needs a lowerer");
    if (lowerer == DataOnlyLowerer.INSTANCE) {
      throw new IllegalArgumentException("a kind that sets no cells needs a lowerer to run");
    }
    Lowerer marked = lowerer instanceof NoCellsLowerer ? lowerer : new NoCellsLowerer(lowerer);
    return new ElementKind(name, members, List.of(), reads, marked);
  }

  /// Identifies a kind whose lowerer must give an empty list of forms on success.
  ///
  /// @return true if the kind uses the lowerer supplied by [#noCells]
  public boolean requiresEmptyForms() {
    return lowerer instanceof NoCellsLowerer;
  }
}
