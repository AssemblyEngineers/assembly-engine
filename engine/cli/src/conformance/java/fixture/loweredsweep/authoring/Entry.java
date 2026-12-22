package fixture.loweredsweep.authoring;

import fixture.loweredsweep.shared.Arch;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Solves an arch by lowering its forms, and saves what it was told as text: a line for each cell
/// in the answer's order, then a line for each point of the slot.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("check"), List.of(new Name("arch")), (problem, _) -> solve(problem)));
  }

  private static Outcome solve(Problem problem) {
    return switch (problem.lower(Arch.forms())) {
      case Lowered lowered ->
          new Solution(
              new Name("answer"),
              ByteBuffer.wrap(report(lowered).getBytes(StandardCharsets.UTF_8)),
              "Checked",
              List.of());
      case LoweringRefused refused ->
          new Stopped("Refused for " + String.join(", ", refused.causes()), List.of());
    };
  }

  private static String report(Lowered lowered) {
    var report = new StringBuilder();
    lowered
        .cells()
        .forEach((at, cell) ->
            line(report, "cell", at, cell.state().block(), cell.state().properties()));
    lowered
        .slots()
        .get(Arch.RAIL)
        .points()
        .forEach(point ->
            line(
                report,
                "point",
                point.at(),
                point.facing().name().toLowerCase(Locale.ROOT),
                Map.of()));
    return report.toString();
  }

  private static void line(
      StringBuilder report, String word, Position at, String value, Map<String, String> state) {
    report.append(word).append(' ').append(at.x()).append(' ').append(at.y()).append(' ');
    report.append(at.z()).append(' ').append(value);
    new TreeMap<>(state)
        .forEach((name, set) -> report.append(' ').append(name).append('=').append(set));
    report.append('\n');
  }
}
