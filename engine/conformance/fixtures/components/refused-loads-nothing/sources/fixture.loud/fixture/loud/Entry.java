package fixture.loud;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  static {
    if (true) {
      throw new IllegalStateException("loaded");
    }
  }

  public Entry() {
    throw new IllegalStateException("constructed");
  }

  @Override
  public void register(Registry registry) {
    throw new IllegalStateException("registered");
  }
}
