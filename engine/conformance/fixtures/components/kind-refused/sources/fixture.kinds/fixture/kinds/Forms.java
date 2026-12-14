package fixture.kinds;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// The lowerer of the component's element kinds, which the load refuses before it lowers any.
final class Forms implements Lowerer {
  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
