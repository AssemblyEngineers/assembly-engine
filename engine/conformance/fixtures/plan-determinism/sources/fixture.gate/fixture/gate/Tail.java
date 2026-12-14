package fixture.gate;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// The lowerer of `tail`, which counts its optional list of arms without asking whether the design
/// gave one. For an element that leaves the list out the count refuses the element, and no cell of
/// it is written.
final class Tail implements Lowerer {
  @Override
  public List<Form> lower(Element element) {
    element.count(Entry.ARMS);
    return List.of();
  }
}
