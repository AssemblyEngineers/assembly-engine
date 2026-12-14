package fixture.wrapping;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A component built against level 0.5.6 whose lowerer adds two numerators near the end of the
/// range, and so wraps as a `long` does on every machine. The box it clears depends on the wrapped
/// sum, so the plan shows the sum.
public final class Entry implements Component {
  private static final Name LEFT = new Name("left");
  private static final Name RIGHT = new Name("right");

  @Override
  public void register(Registry registry) {
    var members = List.of(Member.number(LEFT), Member.number(RIGHT));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      long sum = element.number(LEFT).numerator() + element.number(RIGHT).numerator();
      var origin = new Position(0, 0, 0);
      // The sum of the largest long and 1 is the smallest long, whose top two bits are 10.
      return List.of(new Form.Clear(new Box(origin, new Position(sum >>> 62, 0, 0))));
    }
  }
}
