package fixture.nocells.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Captures the named input for the guide and its ordinary counterpart.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("survey"),
            List.of(new Name("guide"), new Name("ordinary")),
            (problem, _) ->
                new Solution(
                    new Name("answer"),
                    problem.element().digestOf(new Name("source")),
                    "Captured",
                    List.of())));
  }
}
