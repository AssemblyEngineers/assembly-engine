package fixture.finished.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Each kind can solve from the design, without reading the finished plan.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("set"),
            List.of(new Name("strip"), new Name("cut"), new Name("post")),
            (problem, _) ->
                new Solution(new Name("answer"), problem.element().digest(), "set", List.of())));
  }
}
