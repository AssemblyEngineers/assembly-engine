package fixture.builders.engine;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Lamps, which are logs in a box and may be solved after a bridge they refer to, and a bridge,
/// whose saved answer says what stands in its deck and which sets one block beside its first cell.
public final class Entry implements Component {
  private static final Name BOX = new Name("box");
  private static final Name AFTER = new Name("after");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Role ground =
        registry.role(
            new RoleDeclaration(new Name("ground"), SpatialClass.SURFACE, Scope.UNSCOPED));
    Role paint =
        registry.role(new RoleDeclaration(new Name("paint"), SpatialClass.OVERLAY, Scope.UNSCOPED));
    // The overlay of a painted lamp on the surface of a ground lamp shares the cell with it.
    registry.elementKind(lamps("lamps", body));
    registry.elementKind(lamps("ground", ground));
    registry.elementKind(lamps("paint", paint));
    registry.elementKind(
        new ElementKind(
            new Name("stamp"),
            List.of(new Member(BOX, Member.Type.BOX), Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            new Rail(body)));
    registry.elementKind(
        new ElementKind(
            new Name("bridge"),
            List.of(new Member(BOX, Member.Type.BOX), Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            new Rail(body)));
  }

  private static ElementKind lamps(String name, Role role) {
    return new ElementKind(
        new Name(name),
        List.of(new Member(BOX, Member.Type.BOX), Member.optional(AFTER, Member.Type.ELEMENT)),
        List.of(),
        List.of(new Read.OfDigest(AFTER)),
        new Lamps(role));
  }

  /// Fills the box with upright logs under one role.
  private static final class Lamps implements Lowerer {
    private final Role body;

    Lamps(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) {
      var log = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
      return List.of(new Form.Solid(element.box(BOX), Part.of(body, "lamp", log)));
    }
  }

  /// Waits for a solve, then sets one stone two south of the first cell of the box.
  private static final class Rail implements Lowerer {
    private final Role body;

    Rail(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      try {
        element.dataFile(ANSWER);
      } catch (IllegalStateException absent) {
        throw new LoweringRefusal("missing_solution");
      }
      var first = element.box(BOX).min();
      var beside = new Position(first.x(), first.y(), first.z() + 2);
      var stone = new BlockState("minecraft:stone", Map.of());
      return List.of(new Form.Solid(new Box(beside, beside), Part.of(body, "rail", stone)));
    }
  }
}
