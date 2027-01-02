package fixture.newer.engine;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A component that registers nothing, for a jar that is judged by what its `component.json` says.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
