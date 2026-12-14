package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;

/// The settings of a component as it declares them with [Registry#settings]: values that hold for a
/// whole site, which a site writes in a `settings` block named for the group, and which the
/// component's lowerers, rules and report contributors read through [Element#setting(Name)].
///
/// A setting is declared as an element kind's member is, so it can be optional, a choice or an
/// exact number. A member of type [Member.Type#DATA_FILE], [Member.Type#ELEMENT] or
/// [Member.Type#ELEMENTS] is refused, since a group is no element kind and holds no file or element
/// name the model hash could miss.
///
/// @param group the group's name, which the site's `settings` block is named for
/// @param members the settings, in the order declared
/// @param presentation the settings' display facts and ordered display groups
public record SettingsDeclaration(
    Name group, List<Member> members, MemberPresentation.Kind presentation) {
  /// Checks the parts and copies the members.
  ///
  /// @throws NullPointerException when the group or the list of members is null, or a member is
  ///   null
  public SettingsDeclaration {
    Objects.requireNonNull(group, "a group of settings needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "a group of settings needs its members"));
    Objects.requireNonNull(presentation, "settings presentation");
  }

  /// Declares settings without presentation facts.
  public SettingsDeclaration(Name group, List<Member> members) {
    this(group, members, new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Declares presentation for the settings without changing their types or order.
  public SettingsDeclaration withPresentation(MemberPresentation.Kind facts) {
    return new SettingsDeclaration(group, members, facts);
  }
}
