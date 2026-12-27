package test.current.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;

/// A guide observes the world. Followers copy a short prefix and save their input digests.
public final class Entry implements Component, Lowerer {
  private static final Name LINE = new Name("line");
  private static final Name SOURCE = new Name("source");
  private static final Name OFFSET = new Name("offset");

  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("traffic"), List.of(Member.choice(new Name("side"), "right", "left"))));
    registry.elementKind(
        new ElementKind(
            new Name("guide"),
            List.of(
                Member.optional(OFFSET, Member.Type.INTEGER),
                Member.solvedDataFile(LINE),
                Member.solvedDataFile(new Name("note"))),
            List.of(),
            List.of(),
            this));
    var source = Member.optional(SOURCE, Member.Type.ELEMENT);
    registry.elementKind(ElementKind.dataOnly(new Name("marker"), List.of()));
    var marked = new Read.OfDigest(SOURCE, LINE);
    registry.elementKind(copy("copy", source, marked));
    registry.elementKind(copy("plan", source, marked));
    registry.elementKind(copy("plain", source, new Read.OfDigest(SOURCE)));
    registry.elementKind(copy("many", Member.optional(SOURCE, Member.Type.ELEMENTS), marked));
    var fallback = MemberPresentation.builder().defaultElement(new Name("guide")).build();
    var declaration = new MemberPresentation.Declaration(source, fallback, List.of());
    registry.elementKind(
        copy("fallback", source, marked)
            .withPresentation(new MemberPresentation.Kind(List.of(declaration), List.of())));
  }

  private ElementKind copy(String name, Member source, Read read) {
    return new ElementKind(
        new Name(name),
        List.of(
            source,
            Member.optional(OFFSET, Member.Type.INTEGER),
            Member.solvedDataFile(LINE),
            Member.optional(Member.openName(new Name("slot"), new Name("slots")))),
        List.of(),
        List.of(read),
        this);
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(LINE)) throw new LoweringRefusal("missing_solution");
    var answer = element.dataFile(LINE);
    if (answer.remaining() < 2 || answer.get(0) != 1) throw new LoweringRefusal("stale_solution");
    int offset = answer.get(1);
    if (!element.has(OFFSET)) {
      if (answer.remaining() != 2) throw new LoweringRefusal("stale_solution");
      return List.of();
    }
    if (offset != element.integer(OFFSET)) throw new LoweringRefusal("stale_solution");
    if (!element.name().text().equals("plain")) {
      check(answer, 2, element.digest());
      if (element.has(SOURCE)) {
        if (element.name().text().equals("many")) {
          for (int i = 0; i < element.count(SOURCE); i++)
            check(answer, 34 + 32 * i, element.digestOf(SOURCE, i));
        } else {
          check(answer, 34, element.digestOf(SOURCE));
        }
      }
    }
    return List.of();
  }

  private static void check(java.nio.ByteBuffer answer, int offset, java.nio.ByteBuffer digest)
      throws LoweringRefusal {
    for (int i = 0; i < digest.remaining(); i++) {
      if (answer.remaining() <= offset + i || answer.get(offset + i) != digest.get(i)) {
        throw new LoweringRefusal("stale_solution");
      }
    }
  }
}
