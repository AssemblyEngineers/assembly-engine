package fixture.shapes;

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
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The three kinds used by the unread facet case.
public final class Shapes implements Component {
  private static final Name AT = new Name("at");
  private static final Name BLOCK = new Name("block");
  private static final Name ROLE = new Name("role");
  private static final Name MODE = new Name("mode");
  private static final Name ON = new Name("on");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Role earth =
        registry.role(new RoleDeclaration(new Name("earth"), SpatialClass.EARTH, Scope.UNSCOPED));
    Member at = new Member(AT, Member.Type.BOX);
    registry.elementKind(
        new ElementKind(
            new Name("piece"),
            List.of(
                at,
                new Member(BLOCK, Member.Type.RESOURCE_ID),
                new Member(ROLE, Member.Type.INTEGER)),
            List.of(),
            List.of(),
            new Kind(0, body, earth)));
    registry.elementKind(
        new ElementKind(
            new Name("tower"), List.of(at), List.of(), List.of(), new Kind(1, body, earth)));
    registry.elementKind(
        new ElementKind(
            new Name("shadow"),
            List.of(new Member(MODE, Member.Type.INTEGER), new Member(ON, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfFacet(ON, body.name())),
            new Kind(2, body, earth)));
  }

  private static final class Kind implements Lowerer {
    private final int kind;
    private final Role body;
    private final Role earth;

    private Kind(int kind, Role body, Role earth) {
      this.kind = kind;
      this.body = body;
      this.earth = earth;
    }

    @Override
    public List<Form> lower(Element element) {
      if (kind == 0) {
        Part part =
            Part.earth(
                earth,
                "piece",
                new BlockState(element.resourceId(BLOCK), Map.of()),
                Firmness.YIELDING);
        return List.of(new Form.Solid(element.box(AT), part));
      }
      if (kind == 1) {
        Box box = element.box(AT);
        Position over = new Position(box.max().x(), box.max().y() + 1, box.max().z());
        return List.of(
            new Form.Solid(box, Part.of(body, "a", new BlockState("minecraft:stone", Map.of()))),
            new Form.Stamp(
                new Anchor.GroundBelow(new Anchor.At(over), List.of("minecraft:bedrock")),
                0,
                Map.of(
                    new Position(0, 1, 0),
                    Part.of(body, "b", new BlockState("minecraft:grass_block", Map.of())))));
      }
      return List.of(
          new Form.Cells(
              Map.of(
                  new Position(14, 1, 4),
                  Part.of(body, "shadow", new BlockState("minecraft:stone", Map.of())))));
    }
  }
}
