package fixture.physics;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A data-only pack that refuses every code-loading route.
public final class Entry implements Component {
  static {
    if (true) {
      throw new IllegalStateException("loaded");
    }
  }

  /// Refuses construction of the data-only pack.
  public Entry() {
    throw new IllegalStateException("constructed");
  }

  @Override
  public void register(Registry registry) {
    throw new IllegalStateException("registered");
  }
}
