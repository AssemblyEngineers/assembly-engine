package test.cover.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Saves the digest the cover checks when it lowers.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("cover"),
            List.of(new Name("cap"), new Name("sleeve")),
            (problem, _) -> solve(problem)));
  }

  private static Solution solve(Problem problem) {
    var on = new Name("on");
    var element = problem.element();
    var answer = element.has(on) ? element.digestOf(on) : ByteBuffer.allocate(0);
    return new Solution(new Name("answer"), answer, "Checked cover", List.of());
  }
}
