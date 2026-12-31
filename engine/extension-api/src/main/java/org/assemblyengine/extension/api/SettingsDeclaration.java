package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;

/// A component's one assembly-wide settings group, declared with
/// [Registry#settings(SettingsDeclaration)]. An assembly may supply a `settings` block named for
/// the group. A written block must supply every required setting. Read the component's settings
/// through [Element#setting(Name)].
///
/// Registration requires unique setting names and rejects [Member.Type#DATA_FILE],
/// [Member.Type#ELEMENT], [Member.Type#ELEMENTS] and [Member.Type#NAME], which is local to an
/// element. Fields of a records setting must be required and use [Member.Type#BOX],
/// [Member.Type#INTEGER], [Member.Type#RESOURCE_ID] or [Member.Type#CHOICE].
///
/// A setting can declare display text, a group, numeric units and bounds, choice text or a scalar
/// default, subject to its type. Setting records have no field presentation.
///
/// @param group the group's name, which the assembly's `settings` block is named for
/// @param members the settings, in the order declared
/// @param presentation the settings' display facts and ordered display groups
public record SettingsDeclaration(
    Name group, List<Member> members, MemberPresentation.Kind presentation) {
  /// Takes an unmodifiable copy of the settings in declaration order.
  ///
  /// @throws NullPointerException if any argument or member is null
  public SettingsDeclaration {
    Objects.requireNonNull(group, "a group of settings needs a name");
    members = List.copyOf(Objects.requireNonNull(members, "a group of settings needs its members"));
    Objects.requireNonNull(presentation, "settings presentation");
  }

  /// Declares settings without presentation facts.
  ///
  /// @param group the name an assembly uses in its `settings` block
  /// @param members assembly-wide settings in declaration order
  /// @throws NullPointerException if the group, list or any member is null
  public SettingsDeclaration(Name group, List<Member> members) {
    this(group, members, new MemberPresentation.Kind(List.of(), List.of()));
  }

  /// Replaces presentation for the group.
  ///
  /// @param facts presentation for this group's settings and its display groups
  /// @return a group with the same member declarations and the supplied presentation
  /// @throws NullPointerException if the presentation is null
  public SettingsDeclaration withPresentation(MemberPresentation.Kind facts) {
    return new SettingsDeclaration(group, members, facts);
  }
}
