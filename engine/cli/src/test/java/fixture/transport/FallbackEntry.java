package fixture.transport;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Registers scalar settings and member defaults without changing the solved member's shape.
public sealed class FallbackEntry implements Component permits FallbackEntry.Revised {
  private static final Name ANSWER = new Name("answer");
  private static final Member LIMIT = Member.optional(new Name("limit"), Member.Type.INTEGER);
  private static final Member GRADE = Member.optional(Member.number(new Name("grade")));
  private static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "slow", "fast"));
  private static final Member WIDTH = Member.optional(new Name("width"), Member.Type.INTEGER);
  private static final Member PROFILE =
      Member.optional(Member.records(new Name("profile"), GRADE, MODE));
  private final long limit;
  private final boolean suppliesProfileMode;

  public FallbackEntry() {
    this(3, false);
  }

  private FallbackEntry(long limit, boolean suppliesProfileMode) {
    this.limit = limit;
    this.suppliesProfileMode = suppliesProfileMode;
  }

  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("transport_settings"),
            List.of(LIMIT, GRADE, MODE),
            new MemberPresentation.Kind(
                List.of(
                    presented(LIMIT, MemberPresentation.builder().defaultValue(limit)),
                    presented(GRADE, MemberPresentation.builder().defaultValue(new Rational(3, 2))),
                    presented(MODE, MemberPresentation.builder().defaultValue("fast"))),
                List.of())));
    registry.elementKind(
        new ElementKind(
            new Name("transport"),
            List.of(
                Member.solvedDataFile(ANSWER),
                WIDTH,
                PROFILE,
                Member.optional(new Name("peer"), Member.Type.ELEMENT)),
            List.of(),
            List.of(),
            new CheckPayload(),
            new MemberPresentation.Kind(
                List.of(
                    presented(WIDTH, MemberPresentation.builder().defaultValue(limit)),
                    profilePresentation()),
                List.of())));
  }

  private MemberPresentation.Declaration profilePresentation() {
    var mode = MemberPresentation.builder();
    if (suppliesProfileMode) mode.defaultValue("fast");
    return presented(PROFILE, MemberPresentation.builder())
        .withFields(
            presented(GRADE, MemberPresentation.builder().defaultValue(new Rational(limit, 2))),
            presented(MODE, mode));
  }

  private static MemberPresentation.Declaration presented(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  /// The replacement changes registered defaults while keeping the same declarations and solver.
  public static final class Revised extends FallbackEntry {
    public Revised() {
      super(5, true);
    }
  }

  /// A current solve exposes the payload alone to the lowerer.
  public static final class CheckPayload implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      if (element.has(ANSWER) && element.dataFile(ANSWER).remaining() != 4 * Long.BYTES) {
        throw new IllegalStateException("unexpected solved payload");
      }
      return List.of();
    }
  }
}
