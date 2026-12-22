package fixture.kitsolve.shared;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// Builds the forms of a `wall`: the first section of its kit swept along a straight leg, turned
/// and painted for the way the leg runs and climbs. The lowerer and the solver both build it here,
/// and both run the class from the component's jar, so it keeps to what the allow-list gives.
public final class Walls {
  public static final Role SHELL =
      new Role(new RoleName("kitsolve:shell"), SpatialClass.BODY, Scope.UNSCOPED);

  private static final Name KIT = new Name("kit");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");

  private Walls() {}

  /// The sweep of the element, or the kit's refusal to turn a block to the way the leg runs.
  public static List<Form> forms(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    Position from = element.box(FROM).min();
    Position to = element.box(TO).min();
    long rise = to.y() - from.y();
    long run = StrictMath.abs(to.x() - from.x()) + StrictMath.abs(to.z() - from.z());
    List<Section> profile =
        kit.section(kit.sections().get(0), heading(from, to), rise, run, new Painter());
    List<Anchor> path = List.of(new Anchor.At(from), new Anchor.At(to));
    return List.of(new Form.Sweep(path, profile));
  }

  private static Side heading(Position from, Position to) {
    if (to.x() > from.x()) {
      return Side.EAST;
    }
    if (to.x() < from.x()) {
      return Side.WEST;
    }
    return to.z() > from.z() ? Side.SOUTH : Side.NORTH;
  }

  /// Gives each paint a part of the shell tagged with the paint's name, and leaves out `spare`.
  private static final class Painter implements KitPainter {
    @Override
    public Optional<Part> paint(Name paint, BlockState block) {
      if (paint.equals(new Name("spare"))) {
        return Optional.empty();
      }
      return Optional.of(Part.of(SHELL, paint.text(), block));
    }
  }
}
