package fixture.infrastructure;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A used component that registers no element kind.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
