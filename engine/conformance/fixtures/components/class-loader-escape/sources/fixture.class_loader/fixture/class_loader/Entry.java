package fixture.class_loader;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object own = Entry.class.getClassLoader();
    registry.elementKind(new ElementKind(new Name(own == null ? "none" : "own")));
  }
}
