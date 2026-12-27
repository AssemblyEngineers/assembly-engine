package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;

/// How a component's elements are taken out of the world, declared with
/// [Registry#takeOut(TakeOutDeclaration)]: a design gives an element the value for the member, the
/// plan is applied, and only then is the element deleted. A plan that would release an element
/// whose blocks of a listed role still stand says so and blocks.
///
/// Registration requires an element kind of the component that declares the member as a
/// [Member.Type#CHOICE] with the value, and at least one role, each registered by the component and
/// listed once.
///
/// Two things are not checked and are the component's to keep. A role is listed only when every
/// element kind that writes under it declares the member: the Engine does not know which kind built
/// a block, so it tells the owner of a deleted element to set the member whatever the kind was. A
/// block that the take-out leaves on purpose is written under a role that is not listed, or the
/// plan goes on finding it and the finding never ends.
///
/// @param member the member a design takes an element out with
/// @param value the value of the member that takes the element out
/// @param roles the roles whose blocks count as built, so a role the take-out itself writes under,
///   such as one for restored ground, is left out
public record TakeOutDeclaration(Name member, String value, List<Role> roles) {
  /// Takes an unmodifiable copy of the roles.
  ///
  /// @throws NullPointerException when the member, the value, the list or a role is null
  public TakeOutDeclaration {
    Objects.requireNonNull(member, "a take-out needs a member");
    Objects.requireNonNull(value, "a take-out needs a value");
    roles = List.copyOf(Objects.requireNonNull(roles, "a take-out needs its roles"));
  }
}
