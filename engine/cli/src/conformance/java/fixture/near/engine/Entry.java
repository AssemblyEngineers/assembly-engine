package fixture.near.engine;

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
import org.assemblyengine.extension.api.read.Read;

/// The same solved inputs under different bounds. A style never changes the covered geometry.
public final class Entry implements Component, Lowerer {
  private static final Name AT = new Name("at");
  private static final Name WIDTH = new Name("width");
  private static final Name STYLE = new Name("style");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.elementKind(ElementKind.dataOnly(new Name("style"), List.of()));
    trace(registry, "trace", 0, List.of(WIDTH), List.of());
    trace(registry, "fixed", 2, List.of(), List.of());
    trace(registry, "covered", 0, List.of(), List.of(STYLE));
    trace(registry, "uncovered", 0, List.of(), List.of());
    trace(registry, "shape", 0, List.of(), List.of());
    trace(registry, "faulty", 0, List.of(), List.of());
    trace(registry, "deck", 2, List.of(WIDTH), List.of());
  }

  /// Only a declaration's distance inputs and covered references differ across the cases.
  private void trace(
      Registry registry, String kind, long reach, List<Name> distances, List<Name> covered) {
    var members =
        List.of(
            new Member(AT, Member.Type.BOX),
            new Member(WIDTH, Member.Type.INTEGER),
            Member.optional(new Name("note"), Member.Type.INTEGER),
            Member.optional(STYLE, Member.Type.ELEMENT),
            Member.solvedDataFile(ANSWER));
    var place = new PeerPlace(List.of(AT), reach, 0, 0, distances, List.of(), covered);
    registry.elementKind(
        new ElementKind(
            new Name(kind), members, List.of(), List.of(new Read.OfDigest(STYLE)), this),
        place);
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    var bytes = element.dataFile(ANSWER);
    var digest = element.digest();
    if (bytes.remaining() < digest.remaining()) throw new LoweringRefusal("stale_solution");
    for (int index = 0; index < digest.remaining(); index++) {
      if (bytes.get(index) != digest.get(index)) throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
