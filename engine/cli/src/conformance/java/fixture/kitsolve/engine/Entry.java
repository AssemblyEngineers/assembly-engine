package fixture.kitsolve.engine;

import fixture.kitsolve.shared.Walls;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// Registers the kinds of the kit solver fixtures. The lowerer of a `wall` sweeps what its kit
/// gives and lets the kit's refusal pass. A `probe` has the members of a `wall` and stands one
/// block, so that its solver runs where the kit would refuse the wall and reads no kit but through
/// its solver. A `pair` has no kit of its own and names the element whose kit its solver reads.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("shell"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        ElementKind.noCells(
            new Name("surface_check"),
            List.of(Member.kitFile(new Name("kit"))),
            List.of(),
            new SurfaceCheck()));
    var members =
        List.of(
            Member.kitFile(new Name("kit")),
            new Member(new Name("from"), Member.Type.BOX),
            new Member(new Name("to"), Member.Type.BOX),
            Member.solvedDataFile(new Name("answer")));
    registry.elementKind(
        new ElementKind(new Name("wall"), members, List.of(), List.of(), new Wall()));
    registry.elementKind(
        new ElementKind(new Name("probe"), members, List.of(), List.of(), new Probe()));
    var pair =
        List.of(
            new Member(new Name("beside"), Member.Type.ELEMENT),
            new Member(new Name("from"), Member.Type.BOX),
            Member.solvedDataFile(new Name("answer")));
    registry.elementKind(
        new ElementKind(new Name("pair"), pair, List.of(), List.of(), new Probe()));
    var kit = Member.optional(Member.kitFile(new Name("kit")));
    var extra = Member.optional(Member.kitFile(new Name("extra")));
    var fallback =
        MemberPresentation.builder().defaultDataFile("fixture.walls:kits/wall.aekit").build();
    registry.elementKind(
        new ElementKind(
            new Name("sample"),
            List.of(
                kit,
                extra,
                new Member(new Name("from"), Member.Type.BOX),
                Member.solvedDataFile(new Name("answer"))),
            List.of(),
            List.of(),
            new Probe(),
            new MemberPresentation.Kind(
                List.of(new MemberPresentation.Declaration(kit, fallback, List.of())), List.of())));
  }

  /// Requires partial heights for stone and leaves the cap as a full block.
  private static final class SurfaceCheck implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      var kit = element.kit(new Name("kit"));
      if (!kit.hasSurface(new Name("stone"))
          || kit.hasSurface(new Name("cap"))
          || kit.hasSurface(new Name("missing"))) {
        throw new LoweringRefusal("unexpected surfaces");
      }
      return List.of();
    }
  }

  /// Stands stone at the element's `from`.
  private static final class Probe implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      var stone = new BlockState("minecraft:stone", Map.of());
      Part part = Part.of(Walls.SHELL, "probe", stone);
      return List.of(new Form.Solid(element.box(new Name("from")), part));
    }
  }

  /// Lowers a `wall` to the sweep its solver checks.
  private static final class Wall implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      return Walls.forms(element);
    }
  }
}
