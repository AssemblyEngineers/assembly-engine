package fixture.named.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Solves a tunnel, asking which elements fit it, and a fit, which asks nothing. The payload is the
/// digest of the target.
public final class Entry implements Authoring {
  private static final Name FITS = new Name("fits");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("bore"), List.of(new Name("tunnel")), (problem, _) -> bore(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("shape"), List.of(new Name("fit")), (problem, _) -> solution(problem)));
  }

  private static Outcome bore(Problem problem) {
    problem.namedBy(FITS);
    return solution(problem);
  }

  private static Solution solution(Problem problem) {
    var own = problem.element().digest();
    var payload = ByteBuffer.allocate(own.remaining()).put(own).flip();
    return new Solution(new Name("answer"), payload, "Solved", List.of());
  }
}
