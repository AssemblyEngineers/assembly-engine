package fixture.others.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Solves a deck of the first component from the piers of this one.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("span"),
            List.of(new Name("deck")),
            (problem, _) -> {
              problem.peers(new Name("pier"));
              var own = problem.element().digest();
              var payload = ByteBuffer.allocate(own.remaining()).put(own).flip();
              return new Solution(new Name("answer"), payload, "Asked", List.of());
            }));
  }
}
