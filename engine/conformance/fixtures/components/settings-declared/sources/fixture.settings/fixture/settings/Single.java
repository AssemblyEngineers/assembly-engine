package fixture.settings;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The lowerer of `ruled`, `reported` and `aborting`: one cell of stone, which reads no setting.
final class Single implements Lowerer {
  private final Role role;

  Single(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    long x = element.integer(Entry.X);
    Part part = Part.of(role, "single", new BlockState("minecraft:stone", Map.of()));
    return List.of(new Form.Solid(new Box(new Position(x, 0, 4), new Position(x, 0, 4)), part));
  }
}
