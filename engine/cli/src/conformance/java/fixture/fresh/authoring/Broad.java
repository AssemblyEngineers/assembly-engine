package fixture.fresh.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// The reference computes the width of the named span from every interval that meets it.
public final class Broad implements Authoring {
  private static final Name LEFT = new Name("left");
  private static final Name RIGHT = new Name("right");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("broad"), List.of(Entry.TRACE), (problem, _) -> shape(problem)));
  }

  private static Solution shape(Problem problem) {
    var target = problem.element();
    var spans = problem.peers(new Name("span"));
    var neighbor = target.element(new Name("neighbor"));
    var subject = spans.stream().filter(s -> s.name().equals(neighbor)).findFirst().orElseThrow();
    long width = target.integer(Entry.WIDTH);
    for (Element span : spans) {
      if (span.integer(LEFT) <= subject.integer(RIGHT)
          && subject.integer(LEFT) <= span.integer(RIGHT)) {
        width = Math.min(width, span.integer(Entry.WIDTH));
      }
    }
    return Entry.answer(target, width);
  }
}
