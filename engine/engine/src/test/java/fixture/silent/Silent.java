package fixture.silent;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A component with no aspect definitions.
public final class Silent implements Component {
  @Override
  public void register(Registry registry) {}
}
