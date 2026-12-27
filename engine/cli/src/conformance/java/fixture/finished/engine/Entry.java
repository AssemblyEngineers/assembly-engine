package fixture.finished.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.FinishedRuleDeclaration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A strip checks the final blocks above its own cells. A cut or a moved post can clear them.
public final class Entry implements Component, Lowerer, PositionedRule {
  private static final Name AT = new Name("at");
  private static final Name OLD = new Name("old");
  private static final Name HEIGHT = new Name("height");
  private static final Name ON = new Name("on");
  private static final Name CUT = new Name("cut");
  private static final Name CLEAR = new Name("clear");
  private static final Name STRIP = new Name("strip");
  private static final Member BOX = new Member(AT, Member.Type.BOX);
  private static final Member ANSWER = Member.solvedDataFile(new Name("answer"));
  private final Role role =
      new Role(new RoleName("finished:body"), SpatialClass.BODY, Scope.UNSCOPED);

  @Override
  public void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            STRIP,
            List.of(
                BOX,
                new Member(HEIGHT, Member.Type.INTEGER),
                ANSWER,
                Member.optional(CLEAR, Member.Type.INTEGER),
                Member.optional(OLD, Member.Type.BOX)),
            List.of(),
            List.of(),
            this));
    registry.elementKind(
        new ElementKind(
            CUT,
            List.of(
                BOX,
                Member.optional(CLEAR, Member.Type.INTEGER),
                ANSWER,
                Member.optional(OLD, Member.Type.BOX)),
            List.of(),
            List.of(),
            this));
    registry.elementKind(
        new ElementKind(
            new Name("post"),
            List.of(
                BOX,
                Member.optional(CLEAR, Member.Type.INTEGER),
                Member.optional(OLD, Member.Type.BOX),
                new Member(ON, Member.Type.ELEMENT),
                ANSWER),
            List.of(),
            List.of(new Read.OfDigest(ON)),
            this));
    registry.finishedRule(new FinishedRuleDeclaration(STRIP, new Name("clear"), 64, this));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    try {
      var saved = element.dataFile(new Name("answer"));
      var digest = element.digest();
      if (saved.remaining() != digest.remaining()) throw new LoweringRefusal("stale_solution");
      for (int i = 0; i < digest.remaining(); i++) {
        if (saved.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
      }
    } catch (IllegalStateException missing) {
      throw new LoweringRefusal("missing_solution");
    }
    var at = element.box(AT);
    if (element.has(CLEAR)) return List.of(solid(at, "minecraft:air"));
    if (element.has(OLD))
      return List.of(solid(element.box(OLD), "minecraft:air"), solid(at, "minecraft:stone"));
    return List.of(solid(at, "minecraft:stone"));
  }

  private Form solid(Box box, String block) {
    return new Form.Solid(box, Part.of(role, "body", new BlockState(block, Map.of())));
  }

  @Override
  public List<Problem> problems(Element element, WorldView view) {
    var box = element.box(AT);
    int height = (int) element.integer(HEIGHT);
    var problems = new ArrayList<Problem>();
    for (int z = (int) box.min().z(); z <= box.max().z(); z++) {
      for (int x = (int) box.min().x(); x <= box.max().x(); x++) {
        int y = (int) box.max().y();
        for (int step = 1; step <= height; step++) {
          if (!view.block(x, y + step, z).equals("minecraft:air")) {
            problems.add(new Problem("occupied column", List.of(new Position(x, y + step, z))));
            break;
          }
        }
      }
    }
    return problems;
  }
}
