package fixture.peers.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The component as the peer cases start with it: a pier is 4 high and a style rises 1.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Kinds.solved(registry, 4, 1);
    Kinds.mark(registry);
  }
}
