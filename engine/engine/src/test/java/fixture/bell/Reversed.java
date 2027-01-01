package fixture.bell;

import java.util.List;
import org.assemblyengine.extension.api.ElementKind;

/// The same claims in the opposite registration order.
public final class Reversed extends Faults {
  @Override
  protected List<ElementKind> kinds() {
    var kinds = super.kinds();
    return List.of(kinds.get(2), kinds.get(1), kinds.get(0));
  }
}
