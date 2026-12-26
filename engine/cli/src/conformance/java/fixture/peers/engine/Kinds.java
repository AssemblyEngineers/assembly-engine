package fixture.peers.engine;

import java.util.List;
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

/// Registers what the peer cases are about. A `pier` has a member of each type whose read a peer
/// answers differently, or could. A `deck` is solved and may name a pier. A `mark` is data only and
/// holds a required data file.
///
/// A solved file starts with the digest of its own element, and lowering refuses it as stale when
/// the element's digest differs from it. No lowerer sets a cell.
final class Kinds {
  static final Name ANSWER = new Name("answer");
  private static final Member AT = new Member(new Name("at"), Member.Type.BOX);

  private Kinds() {}

  /// Registers the data-only kind `mark`.
  static void mark(Registry registry) {
    var stamp = new Member(new Name("stamp"), Member.Type.DATA_FILE);
    registry.elementKind(ElementKind.dataOnly(new Name("mark"), List.of(AT, stamp)));
  }

  /// Registers the solved kinds and the `style` settings.
  ///
  /// @param height the default height of a pier
  /// @param rise the default of the setting that a pier's `rise` inherits
  static void solved(Registry registry, long height, long rise) {
    var setting = Member.optional(new Name("rise"), Member.Type.INTEGER);
    registry.settings(
        new SettingsDeclaration(
            new Name("style"),
            List.of(setting),
            new MemberPresentation.Kind(
                List.of(declared(setting, MemberPresentation.builder().defaultValue(rise).build())),
                List.of())));
    registry.elementKind(pier(height));
    var on = Member.optional(new Name("on"), Member.Type.ELEMENT);
    registry.elementKind(
        new ElementKind(
            new Name("deck"),
            List.of(AT, on, Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            new Solved()));
  }

  private static ElementKind pier(long defaultHeight) {
    var height = Member.optional(new Name("height"), Member.Type.INTEGER);
    var rise = Member.optional(new Name("rise"), Member.Type.INTEGER);
    var next = Member.optional(new Name("next"), Member.Type.ELEMENT);
    var arm = Member.optional(new Name("arm"), Member.Type.ELEMENT);
    var arms = Member.optional(new Name("arms"), Member.Type.ELEMENTS);
    var notes = Member.optional(new Name("notes"), Member.Type.DATA_FILE);
    var gauge = Member.optional(Member.kitFile(new Name("gauge")));
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                declared(height, MemberPresentation.builder().defaultValue(defaultHeight).build()),
                declared(rise, MemberPresentation.builder().inherits(new Name("rise")).build()),
                declared(
                    notes,
                    MemberPresentation.builder()
                        .defaultDataFile("fixture.peers:notes/plain.txt")
                        .build()),
                declared(
                    gauge,
                    MemberPresentation.builder()
                        .defaultDataFile("fixture.peers:kits/plain.aekit")
                        .build())),
            List.of());
    return new ElementKind(
        new Name("pier"),
        List.of(AT, height, rise, next, arm, arms, notes, gauge, Member.solvedDataFile(ANSWER)),
        List.of(),
        List.of(new Read.OfDigest(arm.name()), new Read.OfDigest(arms.name())),
        new Solved(),
        presentation);
  }

  private static MemberPresentation.Declaration declared(Member member, MemberPresentation facts) {
    return new MemberPresentation.Declaration(member, facts, List.of());
  }

  /// Waits for a solve of the element as it now is.
  private static final class Solved implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
      var answer = element.dataFile(ANSWER);
      var digest = element.digest();
      for (int i = 0; i < digest.remaining(); i++) {
        if (answer.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
      }
      return List.of();
    }
  }
}
