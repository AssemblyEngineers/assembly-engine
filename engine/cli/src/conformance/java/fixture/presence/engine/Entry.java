package fixture.presence.engine;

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
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The answer selects a cell. Neither the solver nor the lowerer reads the source element.
public final class Entry implements Component {
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    register(
        registry,
        Member.optional(new Name("source"), Member.Type.ELEMENT),
        Member.optional(Member.openName(new Name("style"), new Name("tune"))));
  }

  static void register(Registry registry, Member source, Member style) {
    registry.elementKind(ElementKind.dataOnly(new Name("bell"), List.of()));
    var body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("chime"),
            List.of(source, style, Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            new Writer(body)));
  }

  /// Emits a single block at the cell selected by the solver's byte.
  private static final class Writer implements Lowerer {
    private final Role body;

    Writer(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
      var at = new Position(5 + element.dataFile(ANSWER).get(0), 64, 0);
      var stone = new BlockState("minecraft:stone", Map.of());
      return List.of(new Form.Solid(new Box(at, at), Part.of(body, "stone", stone)));
    }
  }
}
