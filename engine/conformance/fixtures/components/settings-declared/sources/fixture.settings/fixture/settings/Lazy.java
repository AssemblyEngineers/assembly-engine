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

/// The lowerer of `lazy`: it reads the radius, catches the exception of a read the site wrote no
/// block for, and gives a cell all the same.
final class Lazy implements Lowerer {
  private final Role role;

  Lazy(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    try {
      element.setting(Entry.RADIUS).integer();
    } catch (IllegalStateException absent) {
      // The engine has already refused the element, whatever happens next.
    }

    long x = element.integer(Entry.X);
    Part part = Part.of(role, "lazy", new BlockState("minecraft:stone", Map.of()));
    return List.of(new Form.Solid(new Box(new Position(x, 0, 2), new Position(x, 0, 2)), part));
  }
}
