package org.assemblyengine.engine.registry.settingsfile;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The one class of a component that `ComponentRegistryTest` packs into a jar, whose group of
/// settings has a setting that names a data file, which the model hash could not cover when a
/// settings block named one: a load refuses it. The class bytes are read from the test classpath,
/// so it uses only the extension API.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("transport"),
            List.of(Member.optional(new Name("table"), Member.Type.DATA_FILE))));
  }
}
