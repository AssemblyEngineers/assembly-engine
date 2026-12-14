package fixture.solveadmission.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Proposes a new solution, using the captured old payload when the element has one.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("route"),
            List.of(new Name("route")),
            (problem, _) -> {
              Name member = new Name("answer");
              var element = problem.element();
              ByteBuffer payload =
                  element.has(member) ? element.dataFile(member) : ByteBuffer.wrap(new byte[] {1});
              return new Solution(member, payload, "replacement", List.of());
            }));
  }
}
