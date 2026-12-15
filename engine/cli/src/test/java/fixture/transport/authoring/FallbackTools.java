package fixture.transport.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;

/// Reads registered fallbacks through the problem, its target and a directly named peer.
public final class FallbackTools implements Authoring {
  private static final Name ANSWER = new Name("answer");
  private static final Member WIDTH = Member.optional(new Name("width"), Member.Type.INTEGER);
  private static final Member GRADE = Member.optional(Member.number(new Name("grade")));
  private static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "slow", "fast"));
  private static final Name PROFILE = new Name("profile");
  private static final int PAYLOAD_BYTES = 4 * Long.BYTES;

  @Override
  public void register(AuthoringRegistry registry) {
    var kinds = List.of(new Name("transport"));
    registry.solver(
        new SolverDeclaration(new Name("route"), kinds, (problem, _) -> solve(problem)));
    registry.solver(
        new SolverDeclaration(new Name("width"), kinds, (problem, _) -> readWidth(problem)));
    registry.solver(
        new SolverDeclaration(new Name("profile"), kinds, (problem, _) -> readProfile(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("skip"),
            kinds,
            (_, _) ->
                new Solution(
                    ANSWER, ByteBuffer.allocate(PAYLOAD_BYTES), "skipped settings", List.of())));
  }

  private static Solution readWidth(Problem problem) {
    var peer = problem.named(new Name("bridge"));
    var payload =
        ByteBuffer.allocate(PAYLOAD_BYTES)
            .putLong(problem.element().integerOrDefault(WIDTH))
            .putLong(peer.integerOrDefault(WIDTH))
            .putLong(peer.integer(WIDTH.name()))
            .putLong(problem.element().integerOrDefault(WIDTH))
            .flip();
    return new Solution(ANSWER, payload, "read widths", List.of());
  }

  private static Solution readProfile(Problem problem) {
    var peer = problem.named(new Name("bridge"));
    var profile = peer.record(PROFILE, 0);
    int mode = modeOrUnknown(profile);
    var grade = profile.numberOrDefault(GRADE);
    var payload =
        ByteBuffer.allocate(PAYLOAD_BYTES)
            .putLong(grade.numerator())
            .putLong(grade.denominator())
            .putLong(mode)
            .putLong(peer.record(PROFILE, 1).choiceOrDefault(MODE))
            .flip();
    return new Solution(ANSWER, payload, "read profiles", List.of());
  }

  private static int modeOrUnknown(RecordValue profile) {
    try {
      return profile.choiceOrDefault(MODE);
    } catch (IllegalArgumentException unavailable) {
      return -1;
    }
  }

  private static Solution solve(Problem problem) {
    var target = problem.element();
    if (target.has(ANSWER) && target.dataFile(ANSWER).remaining() != PAYLOAD_BYTES) {
      throw new IllegalStateException("unexpected previous payload");
    }
    long limit =
        problem.setting(new Name("transport_settings"), new Name("limit")).integerOrDefault();
    var grade = target.setting(new Name("grade")).numberOrDefault();
    int mode = problem.named(new Name("bridge")).setting(new Name("mode")).choiceOrDefault();
    var payload =
        ByteBuffer.allocate(PAYLOAD_BYTES)
            .putLong(limit)
            .putLong(grade.numerator())
            .putLong(grade.denominator())
            .putLong(mode)
            .flip();
    return new Solution(ANSWER, payload, "read settings", List.of());
  }
}
