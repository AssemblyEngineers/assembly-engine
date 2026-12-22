package fixture.filedigest.engine;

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

/// A `sign` is solved over the data file its `look` member names, and lowers only while the answer
/// starts with the digest that its lowerer reads of that file.
public final class Entry implements Component {
  private static final Name AT = new Name("at");
  private static final Name LOOK = new Name("look");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    var members =
        List.of(
            new Member(AT, Member.Type.BOX),
            new Member(LOOK, Member.Type.DATA_FILE),
            Member.solvedDataFile(ANSWER));
    registry.elementKind(
        new ElementKind(new Name("sign"), members, List.of(), List.of(), new Signs(body)));
  }

  /// Sets stone once the answer holds the digest of the file as it is now.
  private static final class Signs implements Lowerer {
    private final Role body;

    Signs(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(ANSWER)) {
        throw new LoweringRefusal("missing_solution");
      }

      ByteBuffer answer = element.dataFile(ANSWER);
      ByteBuffer look = element.dataFileDigest(LOOK);
      if (answer.remaining() != look.remaining()) {
        throw new LoweringRefusal("stale_solution");
      }
      while (look.remaining() > 0) {
        if (answer.get() != look.get()) {
          throw new LoweringRefusal("stale_solution");
        }
      }

      Part part = Part.of(body, "sign", new BlockState("minecraft:stone", Map.of()));
      return List.of(new Form.Solid(element.box(AT), part));
    }
  }
}
