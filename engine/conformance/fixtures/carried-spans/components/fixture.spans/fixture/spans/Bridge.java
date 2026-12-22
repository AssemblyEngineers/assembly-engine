package fixture.spans;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// Stone in the `at` box, which carries the element the `carries` member names over the box `over`.
final class Bridge implements Lowerer {
  static final Name CARRIES = new Name("carries");
  static final Name OVER = new Name("over");

  private final Role body;

  Bridge(Role body) {
    this.body = body;
  }

  @Override
  public List<Form> lower(Element element) {
    Part stone = Part.of(body, "fixture", new BlockState("minecraft:stone", Map.of()));

    return List.of(
        new Form.Solid(element.box(Deck.AT), stone),
        new Form.Carrier(element.element(CARRIES), element.box(OVER)));
  }
}
