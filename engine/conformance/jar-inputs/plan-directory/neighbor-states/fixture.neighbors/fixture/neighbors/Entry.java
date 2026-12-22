package fixture.neighbors;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The block pack of the plan directory cases `covered-walls` and `stair-corners`, which registers
/// nothing: its `families.json` declares for the wall, the fence, the stairs and the torch what the
/// vanilla pack declares, with fewer neighbors.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}
