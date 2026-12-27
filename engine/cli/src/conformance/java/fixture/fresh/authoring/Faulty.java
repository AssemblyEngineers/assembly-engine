package fixture.fresh.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// The deliberately faulty solver sees the named span but omits the spans that touch it.
public final class Faulty implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    new Broad().register(registry);
    registry.solver(
        new SolverDeclaration(
            new Name("narrow"), List.of(Entry.TRACE), (problem, _) -> narrow(problem)));
  }

  private static Solution narrow(Problem problem) {
    var target = problem.element();
    var neighbor = problem.named(target.element(new Name("neighbor")));
    return Entry.answer(
        target, Math.min(target.integer(Entry.WIDTH), neighbor.integer(Entry.WIDTH)));
  }
}
