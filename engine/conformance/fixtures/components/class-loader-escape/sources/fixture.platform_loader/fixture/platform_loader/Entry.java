package fixture.platform_loader;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object platform = ClassLoader.getPlatformClassLoader();
    registry.elementKind(new ElementKind(new Name(platform == null ? "none" : "platform")));
  }
}
