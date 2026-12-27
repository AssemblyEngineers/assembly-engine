package fixture.fresh.engine;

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

/// A trace can inherit its width and name an adjoining span. Its answer begins with the digest of
/// the trace's own members. A span supplies design data without needing a solve of its own.
public final class Entry implements Component, Lowerer {
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    register(registry, "small");
  }

  static void register(Registry registry, String inherited) {
    register(registry, inherited, new Entry());
  }

  /// Shares the declarations with the fixture that builds a block from the accepted width.
  static void register(Registry registry, String inherited, Lowerer lowerer) {
    var small = setting("small", 3);
    var large = setting("large", 17);
    registry.settings(
        new SettingsDeclaration(
            new Name("style"),
            List.of(small.member(), large.member()),
            new MemberPresentation.Kind(List.of(small, large), List.of())));
    var width = Member.optional(new Name("width"), Member.Type.INTEGER);
    var left = new Member(new Name("left"), Member.Type.INTEGER);
    var right = new Member(new Name("right"), Member.Type.INTEGER);
    var neighbor = Member.optional(new Name("neighbor"), Member.Type.ELEMENT);
    var facts = MemberPresentation.builder().inherits(new Name(inherited)).build();
    var presentation =
        new MemberPresentation.Kind(
            List.of(new MemberPresentation.Declaration(width, facts, List.of())), List.of());
    registry.elementKind(
        new ElementKind(
            new Name("trace"),
            List.of(
                width,
                Member.optional(left),
                Member.optional(right),
                neighbor,
                Member.solvedDataFile(ANSWER),
                Member.solvedDataFile(new Name("note"))),
            List.of(),
            List.of(new Read.OfDigest(neighbor.name())),
            lowerer,
            presentation));
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("span"), List.of(left, right, new Member(width.name(), Member.Type.INTEGER))));
  }

  private static MemberPresentation.Declaration setting(String name, long value) {
    var member = Member.optional(new Name(name), Member.Type.INTEGER);
    var facts = MemberPresentation.builder().defaultValue(value).build();
    return new MemberPresentation.Declaration(member, facts, List.of());
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    var answer = element.dataFile(ANSWER);
    var digest = element.digest();
    if (answer.remaining() != digest.remaining() + Long.BYTES)
      throw new LoweringRefusal("stale_solution");
    for (int i = 0; i < digest.remaining(); i++) {
      if (answer.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
