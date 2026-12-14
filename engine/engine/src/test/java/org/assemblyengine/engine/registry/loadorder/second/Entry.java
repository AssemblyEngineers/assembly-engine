package org.assemblyengine.engine.registry.loadorder.second;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SeamCondition;

/// The entry of the second of two components that `ComponentRegistryTest` packs into jars. Its
/// class bytes are read from the test classpath, so it uses only the extension API.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name arch = new Name("arch");
    registry.elementKind(new ElementKind(arch));
    registry.seamCondition(new SeamCondition(arch, List.of(), List.of("minecraft:dirt")));
  }
}
