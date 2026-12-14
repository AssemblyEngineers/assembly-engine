package fixture.reports;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import java.util.List;
import java.util.Map;

/// The lowerer of every element kind of the component: stone in the element's `at` box.
final class Kind implements Lowerer {
  static final Name AT = new Name("at");

  private final Role role;

  Kind(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    Part part = Part.of(role, "fixture", new BlockState("minecraft:stone", Map.of()));
    return List.of(new Form.Solid(element.box(AT), part));
  }
}
