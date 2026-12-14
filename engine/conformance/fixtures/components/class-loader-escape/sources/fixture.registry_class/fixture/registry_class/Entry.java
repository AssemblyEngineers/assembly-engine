package fixture.registry_class;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    ClassLoader engine = registry.getClass().getClassLoader();
    Object where = engine.getResource("org/assemblyengine/engine/Engine.class");
    try {
      Class.forName("org.assemblyengine.engine.Engine", false, engine);
      registry.elementKind(new ElementKind(new Name(where == null ? "hidden" : "found")));
    } catch (ClassNotFoundException e) {
      registry.elementKind(new ElementKind(new Name("missing")));
    }
  }
}
