package fixture.takeout.engine;

import java.util.ArrayList;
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
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Spans, which are a deck with rails above it and are taken out by restoring the ground, and
/// overlays that share a deck's cells.
public final class Entry implements Component {
  private static final Name BOX = new Name("box");
  private static final Name REMOVE = new Name("remove");
  private static final Name MATERIAL = new Name("material");

  @Override
  public void register(Registry registry) {
    Role deck = role(registry, "deck", SpatialClass.SURFACE, Scope.UNSCOPED);
    Role rail = role(registry, "rail", SpatialClass.BODY, Scope.UNSCOPED);
    Role mark = role(registry, "mark", SpatialClass.OVERLAY, Scope.UNSCOPED);
    Role tint = role(registry, "tint", SpatialClass.OVERLAY, Scope.UNSCOPED);
    Role claim = role(registry, "claim", SpatialClass.OVERLAY, Scope.SCOPED);
    Role ground = role(registry, "ground", SpatialClass.EARTH, Scope.UNSCOPED);

    registry.elementKind(
        new ElementKind(
            new Name("span"),
            List.of(
                new Member(BOX, Member.Type.BOX),
                Member.optional(Member.choice(REMOVE, "no", "yes")),
                Member.optional(Member.choice(MATERIAL, "bedrock", "stone"))),
            List.of(),
            List.of(),
            new Span(deck, rail, ground)));
    registry.elementKind(overlay("mark", mark));
    registry.elementKind(overlay("tint", tint));
    registry.elementKind(overlay("claim", claim));
    registry.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of(deck, rail, mark)));
  }

  private static Role role(Registry registry, String name, SpatialClass spatialClass, Scope scope) {
    return registry.role(new RoleDeclaration(new Name(name), spatialClass, scope));
  }

  private static ElementKind overlay(String name, Role role) {
    return new ElementKind(
        new Name(name),
        List.of(new Member(BOX, Member.Type.BOX)),
        List.of(),
        List.of(),
        new Overlay(role, name));
  }

  /// Sets logs over its box under its own role. A component's classes cannot use lambdas.
  private static final class Overlay implements Lowerer {
    private final Role role;
    private final String part;

    Overlay(Role role, String part) {
      this.role = role;
      this.part = part;
    }

    @Override
    public List<Form> lower(Element element) {
      var log = new BlockState("minecraft:oak_log", Map.of("axis", "x"));
      return List.of(new Form.Solid(element.box(BOX), Part.of(role, part, log)));
    }
  }

  /// Sets a deck on the bottom layer of the box and rails on the layers above, or takes both out.
  private static final class Span implements Lowerer {
    private final Role deck;
    private final Role rail;
    private final Role ground;

    Span(Role deck, Role rail, Role ground) {
      this.deck = deck;
      this.rail = rail;
      this.ground = ground;
    }

    @Override
    public List<Form> lower(Element element) {
      Box box = element.box(BOX);
      Position min = box.min();
      Position max = box.max();
      var bottom = new Box(min, new Position(max.x(), min.y(), max.z()));
      var stone = new BlockState("minecraft:stone", Map.of());
      boolean remove = element.has(REMOVE) && element.choice(REMOVE) == 1;
      var forms = new ArrayList<Form>();

      if (remove) {
        forms.add(new Form.Solid(bottom, Part.earth(ground, "restore", stone, Firmness.YIELDING)));
      } else {
        boolean ofStone = element.has(MATERIAL) && element.choice(MATERIAL) == 1;
        var material = ofStone ? stone : new BlockState("minecraft:bedrock", Map.of());
        forms.add(new Form.Solid(bottom, Part.of(deck, "deck", material)));
      }
      if (max.y() > min.y()) {
        var above = new Box(new Position(min.x(), min.y() + 1, min.z()), max);
        var log = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
        // Not a ternary: the frame would name the forms' common class, which is not listed.
        if (remove) {
          forms.add(new Form.Clear(above));
        } else {
          forms.add(new Form.Solid(above, Part.of(rail, "rail", log)));
        }
      }
      return forms;
    }
  }
}
