package test.line.engine;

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

/// A line has two solved members. Both must describe the same solve and carry its observations.
public final class Entry implements Component, Lowerer {
  private static final Name ANSWER = new Name("answer");
  private static final Name HISTORY = new Name("history");

  @Override
  public void register(Registry registry) {
    var mode =
        Member.optional(
            Member.choice(
                new Name("mode"),
                "inspect",
                "assert",
                "duplicate",
                "two",
                "wrong",
                "legacy",
                "absent",
                "unkeyed",
                "keyed",
                "exhausted",
                "collision",
                "probe",
                "watch",
                "fresh",
                "exact",
                "report",
                "review",
                "manual"));
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("pin"),
            List.of(
                Member.optional(new Name("on"), Member.Type.ELEMENT),
                Member.optional(new Name("bounds"), Member.Type.BOX),
                Member.optional(
                    Member.records(
                        new Name("steps"),
                        Member.optional(new Name("from"), Member.Type.INTEGER),
                        Member.optional(new Name("to"), Member.Type.INTEGER))),
                Member.optional(Member.openName(new Name("slot"), new Name("slots"))))));
    registry.elementKind(
        new ElementKind(
            new Name("line"),
            List.of(
                mode,
                Member.optional(new Name("source"), Member.Type.ELEMENT),
                Member.solvedDataFile(ANSWER),
                Member.solvedDataFile(HISTORY)),
            List.of(),
            List.of(),
            this));
    var source = Member.optional(new Name("source"), Member.Type.ELEMENT);
    registry.elementKind(
        new ElementKind(
            new Name("relay"),
            List.of(source, Member.solvedDataFile(ANSWER), Member.solvedDataFile(HISTORY)),
            List.of(),
            List.of(new Read.OfDigest(source.name())),
            this));
    var fallback = MemberPresentation.builder().defaultElement(new Name("alpha")).build();
    var declaration = new MemberPresentation.Declaration(source, fallback, List.of());
    var note = Member.optional(new Name("note"), Member.Type.DATA_FILE);
    registry.elementKind(
        ElementKind.dataOnly(new Name("marker"), List.of(source, note))
            .withPresentation(new MemberPresentation.Kind(List.of(declaration), List.of())));
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("forward"), List.of(Member.choice(new Name("mode"), "fast", "slow"))));
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("reverse"), List.of(Member.choice(new Name("mode"), "slow", "fast"))));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER) || !element.has(HISTORY))
      throw new LoweringRefusal("missing_solution");
    var answer = element.dataFile(ANSWER);
    var history = element.dataFile(HISTORY);
    if (answer.remaining() != history.remaining()) throw new LoweringRefusal("stale_solution");
    for (int i = 0; i < answer.remaining(); i++) {
      if (answer.get(i) != history.get(i)) throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
