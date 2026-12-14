package org.assemblyengine.engine.registry.loadorder.first;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SeamCondition;

/// The entry of the first of two components that `ComponentRegistryTest` packs into jars. Its class
/// bytes are read from the test classpath, so it uses only the extension API.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    registry.elementKind(new ElementKind(beam));
    registry.seamCondition(new SeamCondition(beam, List.of(), List.of("minecraft:stone")));
  }
}
