package fixture.barrier;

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

public final class Barrier implements Component {
  @Override
  public void register(Registry registry) {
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
    private final Role body;
    private final Name at;

    Pile(Role body, Name at) {
      this.body = body;
      this.at = at;
    }

    @Override
    public List<Form> lower(Element element) {
      hold();
      return List.of(
          new Form.Solid(
              element.box(at), Part.of(body, "pile", new BlockState("minecraft:stone", Map.of()))));
    }

    // Waits until the thread is interrupted. A synchronized method holds its monitor with no
    // handler, and the catch takes the interrupt as an `Exception`, which a component may catch.
    private synchronized void hold() {
      try {
        while (true) {
          wait();
        }
      } catch (Exception interrupted) {
        // The interrupt lets lowering go on.
      }
    }
  }
}
