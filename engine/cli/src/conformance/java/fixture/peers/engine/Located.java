package fixture.peers.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The peer fixture with a bounded place on each solved kind.
public final class Located implements Component {
  @Override
  public void register(Registry registry) {
    Kinds.solved(registry, 4, 1, true);
    Kinds.mark(registry);
  }
}
