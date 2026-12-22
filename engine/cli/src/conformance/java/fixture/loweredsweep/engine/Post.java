package fixture.loweredsweep.engine;

import fixture.loweredsweep.shared.Arch;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;

/// Stands one gate at each point of the slot, so a plan's cells give the points and their sides.
final class Post implements PartLowerer {
  @Override
  public Map<Position, Part> lower(Element element) {
    return Map.of(new Position(0, 0, 0), Arch.gate("post"));
  }
}
