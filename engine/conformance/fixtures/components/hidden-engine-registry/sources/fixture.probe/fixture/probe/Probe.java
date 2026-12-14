package fixture.probe;

import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Names the engine's registry, which loads this class and is no part of the API. The class literal
/// throws when it runs, since this class's loader looks for it only in its own jar. The class is
/// compiled from a stub that no jar holds.
public final class Probe implements Component {
  @Override
  public void register(Registry registry) {
    Object engine = ComponentRegistry.class;
  }
}
