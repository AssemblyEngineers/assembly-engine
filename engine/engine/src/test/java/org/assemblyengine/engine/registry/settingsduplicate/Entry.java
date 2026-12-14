package org.assemblyengine.engine.registry.settingsduplicate;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The one class of a component that `ComponentRegistryTest` packs into a jar, which makes two
/// `settings` calls: a load refuses the second as a duplicate group. The class bytes are read from
/// the test classpath, so it uses only the extension API.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("transport"),
            List.of(Member.optional(new Name("min_radius"), Member.Type.INTEGER))));
    registry.settings(
        new SettingsDeclaration(
            new Name("roads"), List.of(Member.optional(new Name("width"), Member.Type.INTEGER))));
  }
}
