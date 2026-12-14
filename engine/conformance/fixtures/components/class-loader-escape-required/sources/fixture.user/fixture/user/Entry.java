package fixture.user;

import fixture.helper.api.Classes;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    see(registry, "registry", Classes.of(registry).getClassLoader());
    Object own = Entry.class.getClassLoader();
    see(registry, "own", Classes.of(own).getClassLoader());
  }

  private static void see(Registry registry, String label, ClassLoader engine) {
    if (engine == null) {
      registry.elementKind(new ElementKind(new Name(label + "_null")));
      return;
    }
    Object where = engine.getResource("org/assemblyengine/engine/registry/ComponentRegistry.class");
    String kind;
    try {
      Class.forName("org.assemblyengine.engine.registry.ComponentRegistry", false, engine);
      kind = where == null ? "_class_only" : "_found";
    } catch (ClassNotFoundException e) {
      kind = where == null ? "_missing" : "_resource_only";
    }
    registry.elementKind(new ElementKind(new Name(label + kind)));
  }
}
