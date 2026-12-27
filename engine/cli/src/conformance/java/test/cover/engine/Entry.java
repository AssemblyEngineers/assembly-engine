package test.cover.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;

/// Covers depend on their line's solution. A line that reads their design must not make them wait
/// for one another. The optional list also lets a cap name a crossing line.
public final class Entry implements Component, Lowerer {
  private static final Name ON = new Name("on");
  private static final Name ACROSS = new Name("across");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            Member.optional(ON, Member.Type.ELEMENT),
            Member.optional(new Name("from"), Member.Type.INTEGER),
            Member.optional(new Name("to"), Member.Type.INTEGER),
            Member.optional(Member.integers(new Name("from_at"))),
            Member.optional(Member.integers(new Name("to_at"))),
            Member.optional(Member.elements(ACROSS)),
            Member.optional(new Name("width"), Member.Type.INTEGER),
            Member.optional(Member.openName(new Name("slot"), new Name("slots"))),
            Member.solvedDataFile(ANSWER));
    registry.elementKind(
        new ElementKind(
            new Name("cap"),
            members,
            List.of(),
            List.of(new Read.OfDigest(ON), new Read.OfDigest(ACROSS)),
            this));
    registry.elementKind(
        new ElementKind(
            new Name("sleeve"), members, List.of(), List.of(new Read.OfDigest(ON)), this));
    registry.elementKind(
        ElementKind.dataOnly(new Name("clips"), List.of(Member.optional(Member.elements(ON)))));
    var on = Member.optional(ON, Member.Type.ELEMENT);
    var fallback = MemberPresentation.builder().defaultElement(new Name("main")).build();
    var declaration = new MemberPresentation.Declaration(on, fallback, List.of());
    registry.elementKind(
        ElementKind.dataOnly(new Name("lining"), List.of(on))
            .withPresentation(new MemberPresentation.Kind(List.of(declaration), List.of())));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    var answer = element.dataFile(ANSWER);
    if (!element.has(ON)) return List.of();
    var digest = element.digestOf(ON);
    if (answer.remaining() != digest.remaining()) throw new LoweringRefusal("stale_solution");
    for (int i = 0; i < digest.remaining(); i++) {
      if (answer.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
