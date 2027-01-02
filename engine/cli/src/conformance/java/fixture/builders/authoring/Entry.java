package fixture.builders.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.OwnBlocksComplete;
import org.assemblyengine.authoring.api.OwnBlocksUnavailable;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Solvers of a bridge, each of which saves what it was told as its payload, one line for each cell
/// that has an answer. One asks who built each cell of the deck, one which of the deck and of the
/// cell that the bridge's plan writes hold blocks of the bridge's own, and one what those cells
/// held before the design built there.
public final class Entry implements Authoring {
  private static final Name BOX = new Name("box");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("whole"), List.of(new Name("stamp")), (problem, _) -> whole(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("points"), List.of(new Name("stamp")), (problem, _) -> ownBlocks(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("bridge"), List.of(new Name("bridge")), (problem, _) -> builders(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("own"), List.of(new Name("bridge")), (problem, _) -> ownBlocks(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("first"), List.of(new Name("bridge")), (problem, _) -> firstBlocks(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("original"), List.of(new Name("bridge")), (problem, _) -> original(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("standing"),
            List.of(new Name("bridge")),
            (problem, _) -> {
              problem.world().blockState(0, 64, 0);
              return original(problem);
            }));
  }

  /// Ask twice to ensure only distinct cells enter the saved context.
  private static Outcome original(Problem problem) {
    var cells = deckAndRail(problem);
    cells.add(cells.getFirst());
    if (!problem.originalBlocks(List.of()).isEmpty()) throw new IllegalStateException();
    var payload = new StringBuilder();
    problem
        .originalBlocks(cells)
        .forEach((at, state) -> line(payload, at).append(' ').append(state.block()).append('\n'));
    if (!problem.originalBlocks(cells.reversed()).equals(problem.originalBlocks(cells))) {
      throw new IllegalStateException("different originals");
    }
    return solution(payload);
  }

  private static Outcome builders(Problem problem) {
    var payload = new StringBuilder();
    problem
        .builders(deck(problem))
        .forEach((at, builder) ->
            line(payload, at)
                .append(' ')
                .append(builder.element().text())
                .append(' ')
                .append(builder.followsTarget())
                .append('\n'));
    return solution(payload);
  }

  private static Outcome ownBlocks(Problem problem) {
    var payload = new StringBuilder();
    problem.ownBlocks(deckAndRail(problem)).forEach(at -> line(payload, at).append('\n'));
    return solution(payload);
  }

  /// The payload contains only what the whole-element question established.
  private static Outcome whole(Problem problem) {
    var result = problem.ownBlocks();
    if (!result.equals(problem.ownBlocks())) throw new IllegalStateException("different answers");
    var payload = new StringBuilder();
    if (result instanceof OwnBlocksComplete complete) {
      complete.positions().forEach(at -> line(payload, at).append('\n'));
    } else if (result instanceof OwnBlocksUnavailable missing) {
      payload.append(missing.reason());
      missing.cell().ifPresent(at -> line(payload.append(' '), at));
    }
    return solution(payload);
  }

  private static Outcome firstBlocks(Problem problem) {
    var payload = new StringBuilder();
    problem
        .firstBlocks(deckAndRail(problem))
        .forEach((at, first) -> line(payload, at).append(' ').append(first.block()).append('\n'));
    return solution(payload);
  }

  private static List<Position> deckAndRail(Problem problem) {
    var cells = deck(problem);
    var first = problem.element().box(BOX).min();
    cells.add(new Position(first.x(), first.y(), first.z() + 2));
    return cells;
  }

  private static List<Position> deck(Problem problem) {
    var box = problem.element().box(BOX);
    var deck = new ArrayList<Position>();
    for (long z = box.min().z(); z <= box.max().z(); z++) {
      for (long x = box.min().x(); x <= box.max().x(); x++) {
        deck.add(new Position(x, box.min().y(), z));
      }
    }
    return deck;
  }

  private static StringBuilder line(StringBuilder payload, Position at) {
    return payload.append(at.x()).append(',').append(at.y()).append(',').append(at.z());
  }

  private static Outcome solution(StringBuilder payload) {
    var bytes = ByteBuffer.wrap(payload.toString().getBytes(StandardCharsets.UTF_8));
    return new Solution(new Name("answer"), bytes, "Asked", List.of());
  }
}
