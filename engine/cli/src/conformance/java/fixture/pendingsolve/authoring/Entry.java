package fixture.pendingsolve.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Proposes a one-byte solution for a route, so an admitted solve finishes with a result.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("route"),
            List.of(new Name("route")),
            (problem, _) ->
                new Solution(
                    new Name("answer"), ByteBuffer.wrap(new byte[] {1}), "first", List.of())));
  }
}
