package fixture.settings;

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

/// The lowerer of `route`: a row of cells along x as wide as the radius setting, at the height the
/// rounded grade gives when the site wrote one, of dirt for the tunnel mode and of stone otherwise,
/// with the radius published as a feature.
final class Row implements Lowerer {
  private final Role role;

  Row(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    long width = element.setting(Entry.RADIUS).integer();
    long x = element.integer(Entry.X);

    Setting grade = element.setting(Entry.GRADE);
    long y = grade.has() ? grade.number().round() : 0;

    Setting mode = element.setting(Entry.MODE);
    String block = mode.has() && mode.choice() == 1 ? "minecraft:dirt" : "minecraft:stone";

    Part part = Part.of(role, "row", new BlockState(block, Map.of()));
    return List.of(
        new Form.Solid(new Box(new Position(x, y, 0), new Position(x + width - 1, y, 0)), part),
        new Form.Feature(Entry.PUBLISHED, new Value.OfInteger(width)));
  }
}
