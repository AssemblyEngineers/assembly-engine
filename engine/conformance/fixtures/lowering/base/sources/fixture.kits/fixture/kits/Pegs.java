package fixture.kits;

import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;

/// A `peg` is a part element that gives the first part of its own kit at each point of its slot.
final class Pegs implements PartLowerer {
  private static final Name KIT = new Name("kit");

  @Override
  public Map<Position, Part> lower(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    return kit.part(kit.parts().get(0), new Painter());
  }
}
