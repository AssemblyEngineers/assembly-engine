package fixture.fresh.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;

/// Two traces read the same omitted width, directly and through a peer.
public final class Entry implements Authoring {
  static final Name TRACE = new Name("trace");
  static final Name WIDTH = new Name("width");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(new SolverDeclaration(TRACE, List.of(TRACE), (problem, _) -> read(problem)));
  }

  private static Solution read(Problem problem) {
    Element target = problem.element();
    var source = target.name().text().equals("a") ? target : problem.peers(TRACE).getFirst();
    return answer(target, source.integerOrSetting(Member.optional(WIDTH, Member.Type.INTEGER)));
  }

  static Solution answer(Element target, long width) {
    var own = target.digest();
    var bytes = ByteBuffer.allocate(own.remaining() + Long.BYTES).put(own).putLong(width).flip();
    return new Solution(new Name("answer"), bytes, "Width " + width, List.of());
  }
}
