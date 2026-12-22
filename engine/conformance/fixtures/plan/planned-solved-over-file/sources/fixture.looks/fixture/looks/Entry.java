package fixture.looks;

import java.nio.ByteBuffer;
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

/// A component built against level 0.5.24, whose `pane` is solved over the data file its `look`
/// member names. The payload of the solved file starts with the digest of the file the solve read,
/// and the lowerer refuses the element with `stale_solution` once the file no longer has that
/// digest. It hashes nothing itself.
public final class Entry implements Component {
  private static final Name AT = new Name("at");
  private static final Name LOOK = new Name("look");
  private static final Name SOLVED = new Name("solved");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    var members =
        List.of(
            new Member(AT, Member.Type.BOX),
            new Member(LOOK, Member.Type.DATA_FILE),
            new Member(
                SOLVED,
                Member.Type.DATA_FILE,
                Member.Presence.OPTIONAL,
                List.of(),
                List.of(),
                Member.DataFileKind.SOLVED));
    registry.elementKind(
        new ElementKind(new Name("pane"), members, List.of(), List.of(), new Forms(body)));
  }

  private static final class Forms implements Lowerer {
    private final Role body;

    Forms(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(SOLVED)) {
        throw new LoweringRefusal("missing_solution");
      }

      ByteBuffer solved = element.dataFile(SOLVED);
      ByteBuffer look = element.dataFileDigest(LOOK);
      if (solved.remaining() < look.remaining()) {
        throw new LoweringRefusal("stale_solution");
      }
      while (look.remaining() > 0) {
        if (solved.get() != look.get()) {
          throw new LoweringRefusal("stale_solution");
        }
      }

      Part part = Part.of(body, "pane", new BlockState("minecraft:stone", Map.of()));
      return List.of(new Form.Solid(element.box(AT), part));
    }
  }
}
