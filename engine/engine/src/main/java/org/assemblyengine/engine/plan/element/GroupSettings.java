package org.assemblyengine.engine.plan.element;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The settings a plan reads: the group each component declared, and the block the site wrote for
/// each group. An element reads the group of its own component, and the block only when that
/// component is the one the site's block is for, so a component that only a library uses reads
/// nothing of a block another component's group of the same name has.
///
/// @param declared the group each component declared, by component id
/// @param held the site's block for each group, by the group's name
public record GroupSettings(
    Map<String, SettingsDeclaration> declared, Map<String, Site.Settings> held) {
  private static final MemberPresentation.Kind NO_PRESENTATION =
      new MemberPresentation.Kind(List.of(), List.of());

  /// No component declared a group.
  public static final GroupSettings NONE = new GroupSettings(Map.of(), Map.of());

  /// Copies the groups and the blocks.
  public GroupSettings {
    declared = Map.copyOf(declared);
    held = Map.copyOf(held);
  }

  /// What a rule or a report contributor reads of the element's component's group, recording the
  /// refusals its reads make.
  ///
  /// @param element the element
  /// @param refusals receives the refusal of each read of a required setting that is absent
  public SettingReads reads(Site.Extension element, SettingRefusals refusals) {
    return reads(element, refusals, new ReadLog());
  }

  /// What the element reads of its component's group, recording the refusals its reads make. A
  /// component that declared no group has none, and every read of it throws.
  ///
  /// @param element the element
  /// @param refusals receives the refusal of each read of a required setting that is absent
  /// @param log the log of the element's lowerer, which takes the refusal as well
  public SettingReads reads(Site.Extension element, SettingRefusals refusals, ReadLog log) {
    SettingsDeclaration group = declared.get(element.component());
    if (group == null) {
      return new SettingReads(
          element.name(), "", List.of(), NO_PRESENTATION, Optional.empty(), refusals, log);
    }

    String name = group.group().text();
    Optional<Site.Settings> block =
        Optional.ofNullable(held.get(name))
            .filter(settings -> settings.component().equals(element.component()));
    return new SettingReads(
        element.name(), name, group.members(), group.presentation(), block, refusals, log);
  }
}
