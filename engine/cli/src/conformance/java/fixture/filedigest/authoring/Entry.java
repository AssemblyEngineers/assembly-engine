package fixture.filedigest.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Answers a sign with the digest its element reads of the `look` file, and nothing else.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("sign"),
            List.of(new Name("sign")),
            (problem, _) ->
                new Solution(
                    new Name("answer"),
                    problem.element().dataFileDigest(new Name("look")),
                    "Signed",
                    List.of())));
  }
}
