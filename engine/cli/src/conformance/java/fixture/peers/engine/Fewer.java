package fixture.peers.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A later release of the component, which no longer registers the kind `mark`.
public final class Fewer implements Component {
  @Override
  public void register(Registry registry) {
    Kinds.solved(registry, 4, 1);
  }
}
