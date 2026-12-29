package fixture.channel.engine;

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

/// Sets air under either role, or stone under the same role when the channel moves. Grass is the
/// fill that the game turns into another block by itself.
public final class Entry implements Component {
  private static final Name BOX = new Name("box");
  private static final Name FILL = new Name("fill");
  private static final List<String> FILLS = List.of("air", "stone", "grass_block");

  @Override
  public void register(Registry registry) {
    register(
        registry, new RoleDeclaration(new Name("flow"), SpatialClass.BODY, Scope.UNSCOPED, true));
    register(registry, new RoleDeclaration(new Name("dry"), SpatialClass.BODY, Scope.UNSCOPED));
  }

  /// Declares the same role without the opt-in, for a site upgraded between applies.
  public static final class Legacy implements Component {
    @Override
    public void register(Registry registry) {
      Entry.register(
          registry, new RoleDeclaration(new Name("flow"), SpatialClass.BODY, Scope.UNSCOPED));
    }
  }

  private static void register(Registry registry, RoleDeclaration declaration) {
    Role role = registry.role(declaration);
    registry.elementKind(
        new ElementKind(
            declaration.name(),
            List.of(
                new Member(BOX, Member.Type.BOX),
                Member.optional(Member.choice(FILL, "air", "stone", "grass_block"))),
            List.of(),
            List.of(),
            new Channel(role)));
  }

  /// Sets the chosen block under the kind's role.
  private static final class Channel implements Lowerer {
    private final Role role;

    Channel(Role role) {
      this.role = role;
    }

    @Override
    public List<Form> lower(Element element) {
      String block = "minecraft:" + FILLS.get(element.has(FILL) ? element.choice(FILL) : 0);
      return List.of(
          new Form.Solid(element.box(BOX), Part.of(role, "bed", new BlockState(block, Map.of()))));
    }
  }
}
