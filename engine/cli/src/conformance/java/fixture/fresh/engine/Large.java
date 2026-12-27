package fixture.fresh.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The same component with one changed inheritance binding.
public final class Large implements Component {
  @Override
  public void register(Registry registry) {
    Entry.register(registry, "large");
  }
}
