package org.assemblyengine.engine.registry.numberfeature;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// The one class of a component that `ComponentRegistryTest` packs into a jar, whose element kind
/// publishes a feature of type `NUMBER`, which a load refuses. The class bytes are read from the
/// test classpath, so it uses only the extension API.
public final class Entry implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(),
            List.of(Member.number(new Name("grade"))),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
