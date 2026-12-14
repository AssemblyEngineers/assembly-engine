package fixture.masks;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The component of the lowering case `masked`. It is a block pack and registers nothing: its
/// `families.json` gives stone and air masks that list each other under `transition`.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
