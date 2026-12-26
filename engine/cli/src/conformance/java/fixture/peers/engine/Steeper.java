package fixture.peers.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A later release of the component, in which a style rises 3 by default.
public final class Steeper implements Component {
  @Override
  public void register(Registry registry) {
    Kinds.solved(registry, 4, 3);
    Kinds.mark(registry);
  }
}
