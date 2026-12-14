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

/// Registers the scalar settings that the solver reads through its three setting access paths.
public sealed class FallbackEntry implements Component permits FallbackEntry.Revised {
  private static final Name ANSWER = new Name("answer");
  private static final Member LIMIT = Member.optional(new Name("limit"), Member.Type.INTEGER);
  private static final Member GRADE = Member.optional(Member.number(new Name("grade")));
  private static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "slow", "fast"));
  private final long limit;

  public FallbackEntry() {
    this(3);
  }

  private FallbackEntry(long limit) {
    this.limit = limit;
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
                Member.optional(new Name("peer"), Member.Type.ELEMENT)),
            List.of(),
            List.of(),
            new CheckPayload()));
  }

  private static MemberPresentation.Declaration presented(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  /// The replacement uses the same kind and solver and changes only the integer default.
  public static final class Revised extends FallbackEntry {
    public Revised() {
      super(5);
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
