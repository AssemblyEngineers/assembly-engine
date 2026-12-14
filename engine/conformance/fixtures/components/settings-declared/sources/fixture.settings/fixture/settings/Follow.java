package fixture.settings;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The lowerer of `dependent`: a row of dirt as wide as the radius the element it is `on`
/// published.
final class Follow implements Lowerer {
  private final Role role;

  Follow(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    Value published = element.feature(Entry.ON, Entry.PUBLISHED);
    long width = ((Value.OfInteger) published).integer();
    long x = element.integer(Entry.X);
    Part part = Part.of(role, "follow", new BlockState("minecraft:dirt", Map.of()));
    return List.of(
        new Form.Solid(new Box(new Position(x, 0, 6), new Position(x + width - 1, 0, 6)), part));
  }
}
