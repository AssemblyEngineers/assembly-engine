package fixture.nocells.engine;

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

/// A guide and its ordinary counterpart use the same lowerer. Only the follower sets a cell.
public final class Entry implements Component {
  private static final Name X = new Name("x");
  private static final Name SOURCE = new Name("source");
  private static final Name ANSWER = new Name("answer");
  private static final Name GUIDE = new Name("guide");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("datum"), List.of(new Member(new Name("value"), Member.Type.INTEGER))));
    var members = List.of(new Member(SOURCE, Member.Type.ELEMENT), Member.solvedDataFile(ANSWER));
    List<Read> reads = List.of(new Read.OfDigest(SOURCE));
    var guide = new Guide();
    registry.elementKind(ElementKind.noCells(GUIDE, members, reads, guide));
    registry.elementKind(new ElementKind(new Name("ordinary"), members, List.of(), reads, guide));

    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    var x = new Member(X, Member.Type.INTEGER);
    registry.elementKind(
        new ElementKind(
            new Name("follower"),
            List.of(new Member(GUIDE, Member.Type.ELEMENT), x),
            List.of(),
            List.of(new Read.OfDigest(GUIDE)),
            new Writer(body, true)));
    registry.elementKind(
        ElementKind.noCells(new Name("check"), List.of(x), List.of(), new Writer(body, false)));
  }

  /// The saved answer must match the whole digest of the named element.
  private static final class Guide implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
      var answer = element.dataFile(ANSWER);
      var digest = element.digestOf(SOURCE);
      if (answer.remaining() != digest.remaining()) throw new LoweringRefusal("stale_solution");
      for (int i = 0; i < digest.remaining(); i++) {
        if (answer.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
      }
      return List.of();
    }
  }

  /// A check can refuse, succeed or mistakenly give the same form that a follower gives.
  private static final class Writer implements Lowerer {
    private final Role body;
    private final boolean follower;

    Writer(Role body, boolean follower) {
      this.body = body;
      this.follower = follower;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      long x = element.integer(X);
      if (follower) element.digestOf(GUIDE);
      else if (x < 0) throw new LoweringRefusal("Invalid position.");
      else if (x == 0) return List.of();
      var at = new Position(x, 64, 0);
      var stone = Part.of(body, "stone", new BlockState("minecraft:stone", Map.of()));
      return List.of(new Form.Solid(new Box(at, at), stone));
    }
  }
}
