package fixture.resource;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  private final ClassLoader loader = null;

  @Override
  public void register(Registry registry) {
    Object found = loader.getResource("component.json");
    registry.elementKind(new ElementKind(new Name(found == null ? "none" : "found")));
  }
}
