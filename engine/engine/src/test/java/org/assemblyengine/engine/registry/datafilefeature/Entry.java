package org.assemblyengine.engine.registry.datafilefeature;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// A component whose required raw data file feature cannot be published by its lowerer.
public final class Entry implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(),
            List.of(new Member(new Name("profile"), Member.Type.DATA_FILE)),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
