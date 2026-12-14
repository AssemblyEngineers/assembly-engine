package fixture.clock;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(new Name(System.currentTimeMillis() % 2 == 0 ? "even" : "odd")));
  }
}
