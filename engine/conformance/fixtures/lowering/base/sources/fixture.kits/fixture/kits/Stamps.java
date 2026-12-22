package fixture.kits;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// A `stamp` places the first part of its kit at a corner, turned to the side it names. With no
/// room it places the part's `else` part, if it has one.
final class Stamps implements Lowerer {
  private static final Name KIT = new Name("kit");
  private static final Name AT = new Name("at");
  private static final Name SIDE = new Name("side");
  private static final Name ROOM = new Name("room");
  private static final List<Side> SIDES = List.of(Side.NORTH, Side.EAST, Side.SOUTH, Side.WEST);

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    Side side = SIDES.get(element.choice(SIDE));
    Name first = kit.parts().get(0);
    boolean small = element.integer(ROOM) == 0 && kit.hasElse(first);
    Map<Position, Part> cells = kit.part(small ? kit.elsePart(first) : first, new Painter());
    Anchor at = new Anchor.At(element.box(AT).min());
    return List.of(new Form.Stamp(at, Kit.turns(side), cells));
  }
}
