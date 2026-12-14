package fixture.initializer;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  static {
    if (true) {
      throw new IllegalStateException("thrown while initializing");
    }
  }

  @Override
  public void register(Registry registry) {}
}
