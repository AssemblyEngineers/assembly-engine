package fixture.fresh;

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
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// Keeps a count in a static field of two classes, so a load that started from what an earlier load
/// left would show it. `register` registers the kind named by how many times it has run, the first
/// of `once`, `twice` and `thrice`, so a second load in the same Java Virtual Machine that reused
/// this class would register `twice`. The `pile` lowerer gives stone the first time it runs and
/// dirt every time after, so a second plan that reused the loaded lowerer would differ from the
/// first.
public final class Fresh implements Component {
  private static final String[] REGISTERED = {"once", "twice", "thrice"};
  private static int registered;

  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name(REGISTERED[registered])));
    registered = registered + 1;
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Name at = new Name("at");
    registry.elementKind(
        new ElementKind(
            new Name("pile"),
            List.of(new Member(at, Member.Type.BOX)),
            List.of(),
            List.of(),
            new Pile(body, at)));
  }

  private static final class Pile implements Lowerer {
    private static int lowered;

    private final Role body;
    private final Name at;

    Pile(Role body, Name at) {
      this.body = body;
      this.at = at;
    }

    @Override
    public List<Form> lower(Element element) {
      lowered = lowered + 1;
      String block = lowered == 1 ? "minecraft:stone" : "minecraft:dirt";
      return List.of(
          new Form.Solid(element.box(at), Part.of(body, "pile", new BlockState(block, Map.of()))));
    }
  }
}
