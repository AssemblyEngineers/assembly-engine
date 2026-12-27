package test.proposed.engine;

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

/// A published plan supplies a line. Only the trace's own written line determines its place.
public final class Entry implements Component, Lowerer {
  private static final Name PLAN = new Name("plan");
  private static final Name ON = new Name("on");
  private static final Name LINE = new Name("line");
  private static final Name RADIUS = new Name("radius");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            PLAN,
            List.of(new Member(LINE, Member.Type.POSITIONS), Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            this));
    trace(registry, "trace", List.of(), List.of(PLAN, ON));
    trace(registry, "wide", List.of(RADIUS), List.of(PLAN, ON));
    trace(registry, "unknown", List.of(), List.of(ON));
  }

  /// The controls vary only the reach or the declaration covering the plan reference.
  private void trace(Registry registry, String kind, List<Name> distances, List<Name> covered) {
    var members =
        List.of(
            new Member(LINE, Member.Type.POSITIONS),
            new Member(RADIUS, Member.Type.INTEGER),
            Member.optional(PLAN, Member.Type.ELEMENT),
            Member.optional(ON, Member.Type.ELEMENT),
            Member.optional(Member.openName(new Name("mode"), new Name("modes"))),
            Member.solvedDataFile(ANSWER));
    registry.elementKind(
        new ElementKind(
            new Name(kind), members, List.of(), List.of(new Read.OfDigest(PLAN, ANSWER)), this),
        new PeerPlace(List.of(LINE), 0, 0, 0, distances, List.of(), covered));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    var data = element.dataFile(ANSWER);
    var own = element.digest();
    for (int i = 0; i < own.remaining(); i++) {
      if (data.remaining() <= i || data.get(i) != own.get(i))
        throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
