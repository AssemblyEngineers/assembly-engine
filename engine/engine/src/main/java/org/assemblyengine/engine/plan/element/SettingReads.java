package org.assemblyengine.engine.plan.element;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;

/// What one element reads of the settings of its component's group: the settings the group
/// declares, and the values the site's block for the group holds, which are none when the site
/// wrote no block.
///
/// @param element the element's name, which a refusal is for
/// @param group the group's name, empty when the element's component declared none
/// @param declared the settings the group declares, in the order declared
/// @param presentation the registered defaults of the settings
/// @param block the site's block for the group
/// @param refusals receives the refusal of each read of a required setting that is absent
/// @param log the log of the lowerer's reads, which takes the same refusal so that it stands or
///   gives way to a refusal by a read through an element member as the first of them; a rule and a
///   report contributor are given a log nothing else reads
public record SettingReads(
    String element,
    String group,
    List<Member> declared,
    MemberPresentation.Kind presentation,
    Optional<Site.Settings> block,
    SettingRefusals refusals,
    ReadLog log) {
  /// Copies the declared settings.
  public SettingReads {
    declared = List.copyOf(declared);
  }

  /// The setting of the name, which the group declares.
  ///
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when the group declares no setting of that name, or the
  ///   element's component declared no group
  SettingView setting(Name name) {
    Objects.requireNonNull(name, "a setting needs a name");

    Member member =
        declared.stream()
            .filter(candidate -> candidate.name().equals(name))
            .findFirst()
            .orElseThrow(() ->
                new IllegalArgumentException(
                    group.isEmpty()
                        ? "the component of " + element + " declares no settings"
                        : "settings " + group + " declares no setting " + name.text()));
    Optional<Site.MemberValue> value = block.map(held -> held.members().get(member.name().text()));
    return new SettingView(this, member, value);
  }
}
