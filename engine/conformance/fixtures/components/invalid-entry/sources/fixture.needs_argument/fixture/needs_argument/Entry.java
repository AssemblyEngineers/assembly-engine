package fixture.needs_argument;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  public Entry(String name) {}

  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("needs_argument")));
  }
}
