package fixture.gate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The lowerer of `abutment`: stone in its box, a cell of sand on the box's lowest x and z corner
/// above it, and the feature `top`, the box's highest y. The cell is sand when the setting `trim`
/// is set and stone when it is not.
final class Abutment implements Lowerer {
  private final Role role;

  Abutment(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    Box box = element.box(Entry.AT);
    Setting trim = element.setting(Entry.TRIM);
    String tag = trim.has() && trim.resourceId().length() > 0 ? "trimmed" : "bare";

    Part stone = Part.of(role, "abutment", new BlockState("minecraft:stone", Map.of()));
    String capBlock = tag.equals("trimmed") ? "minecraft:sand" : "minecraft:stone";
    Part sand = Part.of(role, tag, new BlockState(capBlock, Map.of()));
    Position cap = new Position(box.min().x(), box.max().y() + 1, box.min().z());

    List<Form> forms = new ArrayList<>();
    forms.add(new Form.Solid(box, stone));
    forms.add(new Form.Cells(Map.of(cap, sand)));
    forms.add(new Form.Feature(Entry.TOP, new Value.OfInteger(box.max().y())));
    return forms;
  }
}
