package fixture.spans;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// Stone in the `at` box, with a span over each box the design gives a span. The members say where
/// the deck needs carrying, never the world around it.
final class Deck implements Lowerer {
  static final Name AT = new Name("at");
  static final Name SPAN = new Name("span");
  static final Name SECOND_SPAN = new Name("second_span");

  private final Role body;

  Deck(Role body) {
    this.body = body;
  }

  @Override
  public List<Form> lower(Element element) {
    Part stone = Part.of(body, "fixture", new BlockState("minecraft:stone", Map.of()));
    var forms = new ArrayList<Form>();
    forms.add(new Form.Solid(element.box(AT), stone));
    if (element.has(SPAN)) {
      forms.add(new Form.Span(element.box(SPAN), "the middle"));
    }
    if (element.has(SECOND_SPAN)) {
      forms.add(new Form.Span(element.box(SECOND_SPAN), "the far end"));
    }

    return forms;
  }
}
