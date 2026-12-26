package fixture.named.authoring;

import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Solves a tunnel, asking which elements fit it, and a fit, which asks nothing. The payload is the
/// digest of the target.
public final class Entry implements Authoring {
  private static final Name AT = new Name("at");
  private static final Name CARRIES = new Name("carries");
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

  /// Guards the tunnel's box, letting in what it carries and what fits it.
  private static Outcome bore(Problem problem) {
    var target = problem.element();
    var further = new LinkedHashSet<Name>();
    if (target.has(CARRIES)) further.add(target.element(CARRIES));
    further.addAll(problem.namedBy(FITS));
    var guard =
        new DesignEdit.GuardBox(
            new Name(target.name().text() + "_guard"),
            target.box(AT),
            Optional.empty(),
            List.copyOf(further));
    var solved = solution(problem);
    return new Solution(
        solved.member(),
        solved.data(),
        solved.summary(),
        solved.stops(),
        solved.storeFiles(),
        List.of(guard));
  }

  private static Solution solution(Problem problem) {
    var own = problem.element().digest();
    var payload = ByteBuffer.allocate(own.remaining()).put(own).flip();
    return new Solution(new Name("answer"), payload, "Solved", List.of());
  }
}
