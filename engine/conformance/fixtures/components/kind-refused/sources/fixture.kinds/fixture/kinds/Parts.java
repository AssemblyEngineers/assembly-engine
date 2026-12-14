package fixture.kinds;

import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;

/// The part lowerer of the component's part kind, which the load refuses before it lowers any.
final class Parts implements PartLowerer {
  @Override
  public Map<Position, Part> lower(Element element) {
    return Map.of();
  }
}
