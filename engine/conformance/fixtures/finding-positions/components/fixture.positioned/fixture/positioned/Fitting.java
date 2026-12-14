package fixture.positioned;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;
import java.util.Map;

/// The part lowerer of the part kind `peg`, which refuses every part element with a message.
final class Fitting implements PartLowerer {
  @Override
  public Map<Position, Part> lower(Element element) throws LoweringRefusal {
    throw new LoweringRefusal("a peg fits no post");
  }
}
