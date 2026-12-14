package fixture.nearbyareas.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Refuses shared work cells before producing any output, locating the subject's area.
public final class Entry implements Authoring {
  private static final Name AREAS = new Name("areas");
  private static final Name BOX = new Name("box");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("grade"), List.of(new Name("earthwork")), (problem, _) -> solve(problem)));
  }

  private static Outcome solve(Problem problem) {
    var areas = new ArrayList<Box>();
    var element = problem.element();
    for (int row = 0; row < element.count(AREAS); row++) {
      areas.add(element.record(AREAS, row).box(BOX));
    }
    for (var peer : problem.intersectingAreaPaths(areas)) {
      for (int row = 0; row < areas.size(); row++) {
        var overlap = intersection(areas.get(row), peer.area().box());
        if (overlap.isPresent()) {
          String reason =
              "Area "
                  + (row + 1)
                  + " overlaps an area in "
                  + peer.area().element().text()
                  + ". Details: Work area overlaps "
                  + peer.area().element().text()
                  + "."
                  + peer.memberPath()
                  + ".";
          var subject = new StopSubject(element.name(), AREAS, row, BOX);
          return new Stopped(reason, List.of(new Stop(reason, overlap.orElseThrow(), subject)));
        }
      }
    }
    return new Solution(new Name("answer"), element.digest(), "Graded", List.of());
  }

  private static Optional<Box> intersection(Box own, Box peer) {
    var min =
        new Position(
            Math.max(own.min().x(), peer.min().x()),
            Math.max(own.min().y(), peer.min().y()),
            Math.max(own.min().z(), peer.min().z()));
    var max =
        new Position(
            Math.min(own.max().x(), peer.max().x()),
            Math.min(own.max().y(), peer.max().y()),
            Math.min(own.max().z(), peer.max().z()));
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) return Optional.empty();
    return Optional.of(new Box(min, max));
  }
}
