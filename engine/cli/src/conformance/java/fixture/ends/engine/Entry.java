package fixture.ends.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// A trace's place covers its line alone. The second list can be queried independently.
public final class Entry implements Component, Lowerer {
  private static final Name LINE = new Name("line");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("style"), List.of(new Member(new Name("grade"), Member.Type.INTEGER))));
    var members =
        List.of(
            Member.optional(LINE, Member.Type.POSITIONS),
            Member.optional(new Name("other"), Member.Type.POSITIONS),
            new Member(new Name("width"), Member.Type.INTEGER),
            Member.optional(new Name("type"), Member.Type.ELEMENT),
            Member.optional(Member.openName(new Name("mode"), new Name("modes"))),
            Member.solvedDataFile(ANSWER));
    var trace = new ElementKind(new Name("trace"), members, List.of(), List.of(), this);
    registry.elementKind(
        trace,
        new PeerPlace(List.of(LINE), 0, 0, 0, List.of(), List.of(), List.of(new Name("type"))));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    var bytes = element.dataFile(ANSWER);
    var digest = element.digest();
    if (bytes.remaining() < digest.remaining()) throw new LoweringRefusal("stale_solution");
    for (int i = 0; i < digest.remaining(); i++) {
      if (bytes.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
