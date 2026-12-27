package fixture.named.authoring;

import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// Solves a tunnel, asking which elements fit it, a fit, which asks nothing, and a fork, which asks
/// and then adds an element that fits it. The payload is the digest of the target.
public final class Entry implements Authoring {
  private static final Name AT = new Name("at");
  private static final Name CARRIES = new Name("carries");
  private static final Name FITS = new Name("fits");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("bore"), List.of(new Name("tunnel")), (problem, _) -> bore(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("shape"), List.of(new Name("fit")), (problem, _) -> solution(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("split"), List.of(new Name("fork")), (problem, _) -> split(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("place"), List.of(new Name("pad")), (problem, _) -> place(problem)));
  }

  /// A pad can look ahead to a new cell without making a claim on any candidate name.
  private static Solution place(Problem problem) {
    var target = problem.element();
    var name = target.name().text();
    var boxes = problem.protectionsForNewElement();
    if (name.equals("both")) problem.protections();
    if (name.equals("spoil")) {
      return proposing(problem, new DesignEdit.GuardBox(new Name("added"), target.box(AT)));
    }
    if (name.equals("candidate")) {
      var cell = target.box(AT).max();
      boolean stopped = boxes.stream().anyMatch(box -> box.max().equals(cell));
      return new Solution(
          new Name("answer"), target.digest(), stopped ? "blocked" : "clear", List.of());
    }
    return solution(problem);
  }

  /// Adds a fit that names the fork, which the answer to its own query could not hold.
  private static Outcome split(Problem problem) {
    problem.namedBy(FITS);
    var fit =
        new DesignEdit.NewElement(
            "fixture.named",
            new Name("fit"),
            new Name("side"),
            List.of(
                new Edit(AT, "{ min = [21, 1, 2] max = [21, 1, 2] }"),
                new Edit(FITS, problem.element().name().text())));
    return proposing(problem, fit);
  }

  /// Guards the tunnel's box, letting in what it carries and what fits it.
  private static Outcome bore(Problem problem) {
    var target = problem.element();
    var further = new LinkedHashSet<Name>();
    if (target.has(CARRIES)) further.add(target.element(CARRIES));
    further.addAll(problem.namedBy(FITS));
    var guard =
        new DesignEdit.GuardBox(
            new Name(target.name().text() + "_guard"),
            target.box(AT),
            Optional.empty(),
            List.copyOf(further));
    return proposing(problem, guard);
  }

  private static Solution proposing(Problem problem, DesignEdit edit) {
    var solved = solution(problem);
    return new Solution(
        solved.member(),
        solved.data(),
        solved.summary(),
        solved.stops(),
        solved.storeFiles(),
        List.of(edit));
  }

  private static Solution solution(Problem problem) {
    var own = problem.element().digest();
    var payload = ByteBuffer.allocate(own.remaining()).put(own).flip();
    return new Solution(new Name("answer"), payload, "Solved", List.of());
  }
}
