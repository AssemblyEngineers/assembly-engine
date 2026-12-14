package fixture.object_class;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object own = getClass().getClassLoader();
    ClassLoader engine = own.getClass().getClassLoader();
    Object where = engine.getResource("org/assemblyengine/engine/Engine.class");
    registry.elementKind(new ElementKind(new Name(where == null ? "hidden" : "found")));
  }
}
