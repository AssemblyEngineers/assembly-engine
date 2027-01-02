package org.assemblyengine.engine.registry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// An element kind a component registered.
///
/// @param name the element kind's name
/// @param component the id of the component that registered it
/// @param members the members its elements hold, in the order the component gave them
/// @param features the features its elements publish, in the order the component gave them
/// @param reads the reads its lowerer makes, in the order the component gave them
/// @param lowers what lowers each of its elements
/// @param roles every role the component registered, by its full name, which the kind's parts may
///   name
/// @param presentation facts for the kind's writable declarations
/// @param peerPlace the conservative bound for nearby peer questions, if given
/// @param nestedBlocks alternate spellings declared for this kind's records members
/// @param aspects checked claims, in declaration order
/// @param values the kind's published values and permitted value reads
public record Registration(
    String name,
    String component,
    List<Member> members,
    List<Member> features,
    // The registry's own `Read` is a read of a site's block packs.
    List<Read> reads,
    Lowers lowers,
    SortedMap<String, Role> roles,
    MemberPresentation.Kind presentation,
    Optional<PeerPlace> peerPlace,
    Optional<ReferencePlace> referencePlace,
    List<NestedBlock> nestedBlocks,
    List<Aspect.Id> aspects,
    ValueDeclarations values) {
  /// Copies the members, the features, the reads and the roles.
  public Registration {
    members = List.copyOf(members);
    features = List.copyOf(features);
    reads = List.copyOf(reads);
    nestedBlocks = List.copyOf(nestedBlocks);
    aspects = List.copyOf(aspects);
    Objects.requireNonNull(peerPlace);
    Objects.requireNonNull(values);
    if (referencePlace.isPresent() && peerPlace.isPresent()) {
      throw new IllegalArgumentException("a kind has only one place");
    }
    var copy = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    copy.putAll(roles);
    roles = Collections.unmodifiableSortedMap(copy);
  }

  /// A registration without aspect claims or published values.
  public Registration(
      String name,
      String component,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowers lowers,
      SortedMap<String, Role> roles,
      MemberPresentation.Kind presentation,
      Optional<PeerPlace> peerPlace,
      Optional<ReferencePlace> referencePlace,
      List<NestedBlock> nestedBlocks) {
    this(
        name,
        component,
        members,
        features,
        reads,
        lowers,
        roles,
        presentation,
        peerPlace,
        referencePlace,
        nestedBlocks,
        List.of(),
        ValueDeclarations.none());
  }

  /// A registration without alternate record spellings or published values.
  public Registration(
      String name,
      String component,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowers lowers,
      SortedMap<String, Role> roles,
      MemberPresentation.Kind presentation,
      Optional<PeerPlace> peerPlace,
      Optional<ReferencePlace> referencePlace) {
    this(
        name,
        component,
        members,
        features,
        reads,
        lowers,
        roles,
        presentation,
        peerPlace,
        referencePlace,
        List.of(),
        List.of(),
        ValueDeclarations.none());
  }

  /// A registration with an ordinary peer place.
  public Registration(
      String name,
      String component,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowers lowers,
      SortedMap<String, Role> roles,
      MemberPresentation.Kind presentation,
      Optional<PeerPlace> peerPlace) {
    this(
        name,
        component,
        members,
        features,
        reads,
        lowers,
        roles,
        presentation,
        peerPlace,
        Optional.empty(),
        List.of(),
        List.of(),
        ValueDeclarations.none());
  }

  /// A registration without a declared peer place.
  public Registration(
      String name,
      String component,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowers lowers,
      SortedMap<String, Role> roles,
      MemberPresentation.Kind presentation) {
    this(name, component, members, features, reads, lowers, roles, presentation, Optional.empty());
  }

  /// A registration without display groups.
  public Registration(
      String name,
      String component,
      List<Member> members,
      List<Member> features,
      List<Read> reads,
      Lowers lowers,
      SortedMap<String, Role> roles) {
    this(
        name,
        component,
        members,
        features,
        reads,
        lowers,
        roles,
        new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Calls the kind's lowerer for one element. A component's lowerer is registered behind a
  /// [org.assemblyengine.engine.solve.Guarded] proxy: a checked exception the class file throws
  /// although `lower` declares only a refusal ends the plan as the cause of an
  /// [java.lang.reflect.UndeclaredThrowableException], and an unchecked exception or an error
  /// propagates unchanged.
  ///
  /// @param element the element as the lowerer reads it
  /// @return a copy of the forms the lowerer gave, in its order
  /// @throws LoweringRefusal when the lowerer refuses the element or gives forms for a kind
  ///   declared to set no cells
  /// @throws NullPointerException when the lowerer gives null or a list holding null
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (lowers instanceof Lowers.DataOnly) {
      return List.of();
    }

    if (!(lowers instanceof Lowers.Forms declaration)) {
      throw new EngineFault("lowered-kind-gives-forms", name + " is a part kind");
    }

    List<Form> forms =
        Objects.requireNonNull(
            declaration.lowerer().lower(element), () -> "the lowerer of " + name + " gave null");
    var copy = new ArrayList<Form>(forms.size());
    for (Form form : forms) {
      copy.add(Objects.requireNonNull(form, () -> "the lowerer of " + name + " gave a null"));
    }
    if (declaration.requiresEmptyForms() && !copy.isEmpty()) {
      throw new LoweringRefusal("A kind declared to set no cells returned forms.");
    }
    return copy;
  }

  /// Calls the part lowerer of a part kind for one element, as [#lower] calls a lowerer.
  ///
  /// @param element the element as the part lowerer reads it
  /// @return a copy of the parts the part lowerer gave, by their offsets
  /// @throws LoweringRefusal when the part lowerer refuses the element
  /// @throws NullPointerException when the part lowerer gives null or a map holding a null key or
  ///   value
  public Map<Position, Part> parts(Element element) throws LoweringRefusal {
    if (!(lowers instanceof Lowers.Parts(PartLowerer lowerer))) {
      throw new EngineFault("lowered-kind-gives-parts", name + " is not a part kind");
    }

    Map<Position, Part> parts =
        Objects.requireNonNull(
            lowerer.lower(element), () -> "the part lowerer of " + name + " gave null");
    // A map's own order is not fixed from one run to the next, and the caller checks the parts in
    // the copy's order, so the copy is in the order of a plan's cell files.
    var copy = new TreeMap<Position, Part>(Coordinates.BOTTOM_UP);
    parts.forEach((at, part) ->
        copy.put(
            Objects.requireNonNull(at, () -> "the part lowerer of " + name + " gave a null offset"),
            Objects.requireNonNull(
                part, () -> "the part lowerer of " + name + " gave a null part")));
    return copy;
  }

  /// Whether the kind is a part kind, whose elements bind to a slot.
  public boolean isPartKind() {
    return lowers instanceof Lowers.Parts;
  }

  /// Whether the kind is data-only, whose elements get no forms from component code and set no
  /// cell.
  public boolean isDataOnly() {
    return lowers instanceof Lowers.DataOnly;
  }

  /// Whether the kind declares that a successful lowering sets no cells.
  public boolean expectsNoCells() {
    return isDataOnly() || (lowers instanceof Lowers.Forms forms && forms.requiresEmptyForms());
  }

  /// Whether the kind has a member of solved data, which a solver writes from the stored world.
  public boolean isSolved() {
    return members.stream().anyMatch(member -> member.dataFileKind() == Member.DataFileKind.SOLVED);
  }
}
