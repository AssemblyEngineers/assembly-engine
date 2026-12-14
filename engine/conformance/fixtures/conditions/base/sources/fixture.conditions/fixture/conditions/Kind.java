package fixture.conditions;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import java.util.List;
import java.util.Map;

/// The lowerer of every element kind of the component. A sweep kind lays one section of its block
/// along the straight path from the first cell of its `from` to the first cell of its `to`, and
/// the other kinds set their `at` box to their block.
final class Kind implements Lowerer {
  static final Name FROM = new Name("from");
  static final Name TO = new Name("to");
  static final Name AT = new Name("at");

  private final boolean sweep;
  private final Role role;
  private final String block;

  Kind(boolean sweep, Role role, String block) {
    this.sweep = sweep;
    this.role = role;
    this.block = block;
  }

  @Override
  public List<Form> lower(Element element) {
    Part part = Part.of(role, "fixture", new BlockState(block, Map.of()));
    if (!sweep) {
      return List.of(new Form.Solid(element.box(AT), part));
    }
    Anchor start = new Anchor.At(element.box(FROM).min());
    Anchor end = new Anchor.At(element.box(TO).min());
    return List.of(new Form.Sweep(List.of(start, end), List.of(new Section(0, 0, part))));
  }
}
