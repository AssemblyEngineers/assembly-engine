package fixture.kits;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// A `wall` sweeps the first section of its kit along a straight leg, turned and painted for the
/// way the leg runs and climbs. The lowerer and the solver both build it here, so they ask the same
/// kit for the same forms. Its `runs` member is the number of sections the kit is to give, which
/// shows that cells of one column were merged.
public final class Walls {
  private static final Name KIT = new Name("kit");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");
  private static final Name RUNS = new Name("runs");
  private static final Name PEGS = new Name("pegs");

  private Walls() {}

  public static List<Form> forms(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    Position from = element.box(FROM).min();
    Position to = element.box(TO).min();
    long rise = to.y() - from.y();
    long run = StrictMath.abs(to.x() - from.x()) + StrictMath.abs(to.z() - from.z());
    List<Section> profile =
        kit.section(kit.sections().get(0), heading(from, to), rise, run, new Painter());
    if (profile.size() != element.integer(RUNS)) {
      throw new IllegalStateException("R-KIT-31: the number of sections");
    }
    List<Anchor> path = List.of(new Anchor.At(from), new Anchor.At(to));
    return List.of(new Form.Sweep(path, profile, List.of(new Slot(PEGS, 0, 4, 4))));
  }

  /// The way a leg along one axis runs.
  public static Side heading(Position from, Position to) {
    if (to.x() > from.x()) {
      return Side.EAST;
    }
    if (to.x() < from.x()) {
      return Side.WEST;
    }
    return to.z() > from.z() ? Side.SOUTH : Side.NORTH;
  }
}
