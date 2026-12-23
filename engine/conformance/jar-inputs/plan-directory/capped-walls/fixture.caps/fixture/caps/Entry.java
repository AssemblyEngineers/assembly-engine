package fixture.caps;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The block pack of the plan directory case `capped-walls`, which registers nothing: its
/// `families.json` declares for the wall, the fence, the pane, the bars and the stairs what the
/// vanilla pack declares, with fewer neighbors.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
