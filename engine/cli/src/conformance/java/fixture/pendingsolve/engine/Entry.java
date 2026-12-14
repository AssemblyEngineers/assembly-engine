package fixture.pendingsolve.engine;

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

/// Registers a route with a solved member, lowering edges through `inputs`, an optional reference
/// it can read while absent, and a lowerer whose `mode` selects how it answers.
public final class Entry implements Component {
  private static final Name MODE = new Name("mode");
  private static final Name X = new Name("x");
  private static final Name INPUTS = new Name("inputs");
  private static final Name OMITTED = new Name("omitted");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(
                new Member(MODE, Member.Type.INTEGER),
                Member.optional(X, Member.Type.INTEGER),
                Member.solvedDataFile(new Name("answer")),
                Member.optional(Member.elements(INPUTS)),
                Member.optional(OMITTED, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfDigest(INPUTS), new Read.OfDigest(OMITTED)),
            new Modes(body)));
  }

  /// Mode 0 sets stone at its `x`, mode 1 needs a solve it lacks, mode 2 finds its solve stale,
  /// mode 3 gives the legacy reason, mode 4 catches a read of the absent reference before needing a
  /// solve, and mode 5 reads the absent reference.
  private static final class Modes implements Lowerer {
    private static final long Y = 64;
    private final Role body;

    Modes(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      long mode = element.integer(MODE);
      if (mode == 1) throw new LoweringRefusal("missing_solution");
      if (mode == 2) throw new LoweringRefusal("stale_solution");
      if (mode == 3) throw new LoweringRefusal("re-solve " + element.name().text());
      if (mode == 4) {
        try {
          element.digestOf(OMITTED);
        } catch (IllegalStateException absent) {
          throw new LoweringRefusal("missing_solution");
        }
      }
      if (mode == 5) element.digestOf(OMITTED);

      if (!element.has(X)) return List.of();
      var at = new Position(element.integer(X), Y, 0);
      var stone = new BlockState("minecraft:stone", Map.of());
      return List.of(new Form.Solid(new Box(at, at), Part.of(body, "stone", stone)));
    }
  }
}
