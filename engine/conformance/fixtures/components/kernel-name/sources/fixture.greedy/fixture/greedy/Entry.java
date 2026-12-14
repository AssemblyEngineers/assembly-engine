package fixture.greedy;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("site")));
    registry.elementKind(new ElementKind(new Name("beam")));
    registry.elementKind(new ElementKind(new Name("owns")));
    registry.elementKind(new ElementKind(new Name("view")));
  }
}
