package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.lowering.PartLowerer;

/// A kind whose elements bind to a sweep slot, registered with [Registry#partKind(PartKind)].
///
/// The engine supplies `on` for the host element and `slot` for the slot name, along with their
/// presentation. Put only the component's own members in the declaration. Their names must be
/// unique and the registry checks their shapes and presentation. The engine stamps the part
/// lowerer's result at each point of the bound slot.
///
/// @param name the part kind's name, the block type a design file writes
/// @param members the members each element of the kind holds beside `on` and `slot`, in order
/// @param lowerer the operation that returns the parts to stamp, keyed by offset
/// @param presentation metadata for the component's members and fields, with ordered display groups
public record PartKind(
    Name name, List<Member> members, PartLowerer lowerer, MemberPresentation.Kind presentation) {
  /// Takes an unmodifiable copy of the members in declaration order.
  ///
  /// @throws NullPointerException if any argument or member is null
  public PartKind {
    Objects.requireNonNull(name, "a part kind needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "a part kind needs its members"));
    Objects.requireNonNull(lowerer, "a part kind needs a part lowerer");
    Objects.requireNonNull(presentation, "kind presentation");
  }

  /// Declares a part kind with no component-supplied presentation.
  ///
  /// @param name the block type used in a design file
  /// @param members writable declarations in declaration order, excluding the reserved `on` and
  ///   `slot` members
  /// @param lowerer the operation that returns the parts to stamp, keyed by offset
  /// @throws NullPointerException if any argument or member is null
  public PartKind(Name name, List<Member> members, PartLowerer lowerer) {
    this(name, members, lowerer, new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Replaces the part kind's presentation.
  ///
  /// @param facts presentation for members and fields declared by the component
  /// @return a part kind with the same member declarations and lowerer and the supplied
  ///   presentation
  /// @throws NullPointerException if the presentation is null
  public PartKind withPresentation(MemberPresentation.Kind facts) {
    return new PartKind(name, members, lowerer, facts);
  }
}
