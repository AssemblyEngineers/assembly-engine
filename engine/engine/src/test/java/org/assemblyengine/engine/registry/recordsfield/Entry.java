package org.assemblyengine.engine.registry.recordsfield;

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
/// declares a records member with a field that holds a data file, which a load refuses. The class
/// bytes are read from the test classpath, so it uses only the extension API.
public final class Entry implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(
                Member.records(
                    new Name("rows"), Member.required(new Name("file"), Member.Type.DATA_FILE))),
            List.of(),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
