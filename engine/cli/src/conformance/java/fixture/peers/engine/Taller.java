package fixture.peers.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A later release of the component, in which a pier is 6 high by default.
public final class Taller implements Component {
  @Override
  public void register(Registry registry) {
    Kinds.solved(registry, 6, 1);
    Kinds.mark(registry);
  }
}
