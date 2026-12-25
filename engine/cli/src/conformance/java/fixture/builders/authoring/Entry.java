package fixture.builders.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Asks who built each cell of a bridge's deck, and saves the answers as its payload, one line for
/// each cell that has one.
public final class Entry implements Authoring {
  private static final Name BOX = new Name("box");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("bridge"), List.of(new Name("bridge")), (problem, _) -> solve(problem)));
  }

  private static Outcome solve(Problem problem) {
    var box = problem.element().box(BOX);
    var deck = new ArrayList<Position>();
    for (long z = box.min().z(); z <= box.max().z(); z++) {
      for (long x = box.min().x(); x <= box.max().x(); x++) {
        deck.add(new Position(x, box.min().y(), z));
      }
    }

    var payload = new StringBuilder();
    problem
        .builders(deck)
        .forEach((at, builder) ->
            payload
                .append(at.x())
                .append(',')
                .append(at.y())
                .append(',')
                .append(at.z())
                .append(' ')
                .append(builder.element().text())
                .append(' ')
                .append(builder.followsTarget())
                .append('\n'));
    var bytes = ByteBuffer.wrap(payload.toString().getBytes(StandardCharsets.UTF_8));
    return new Solution(new Name("answer"), bytes, "Asked", List.of());
  }
}
