package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.lowering.PartLowerer;

/// A part kind as a component registers it with [Registry#partKind]: an element kind whose elements
/// bind to a slot of a sweep, and whose part lowerer gives the parts stamped at each point of that
/// slot. Each element of a part kind holds `on`, the element whose sweep it binds to, and `slot`,
/// the slot's name, beside the members its kind declares.
///
/// @param name the part kind's name, the block type a design file writes
/// @param members the members each element of the kind holds beside `on` and `slot`, in order
/// @param lowerer what lowers each element of the kind
/// @param presentation the optional presentation of writable members and fields
public record PartKind(
    Name name, List<Member> members, PartLowerer lowerer, MemberPresentation.Kind presentation) {
  /// Checks the parts and copies the members.
  ///
  /// @throws NullPointerException when the name, the list, a member or the part lowerer is null
  public PartKind {
    Objects.requireNonNull(name, "a part kind needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "a part kind needs its members"));
    Objects.requireNonNull(lowerer, "a part kind needs a part lowerer");
    Objects.requireNonNull(presentation, "kind presentation");
  }

  /// A part kind with no presentation groups, retaining the existing constructor descriptor.
  public PartKind(Name name, List<Member> members, PartLowerer lowerer) {
    this(name, members, lowerer, new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Copies this kind with presentation attached to its writable declarations.
  public PartKind withPresentation(MemberPresentation.Kind facts) {
    return new PartKind(name, members, lowerer, facts);
  }
}
