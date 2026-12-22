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
              // A local name spelled as an element gives the solver no access to that element.
              Name label = new Name("label");
              if (element.has(label)) refusesAsAnInput(() -> problem.named(element.name(label)));
              ByteBuffer payload =
                  element.has(member) ? element.dataFile(member) : ByteBuffer.wrap(new byte[] {1});
              return new Solution(member, payload, "replacement", List.of());
            }));
  }

  /// Fails the job when the problem hands out an element the target does not name.
  private static void refusesAsAnInput(Runnable named) {
    try {
      named.run();
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new IllegalStateException("a local name gave the solver an element");
  }
}
