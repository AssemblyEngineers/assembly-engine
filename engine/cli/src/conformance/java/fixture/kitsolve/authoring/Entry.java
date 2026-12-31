package fixture.kitsolve.authoring;

import fixture.kitsolve.shared.Walls;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;

/// Solves a `wall` by building the forms its lowerer builds, from the same kit, and writes the
/// cells the Engine lowers them to: one line for each, as the position and the content. A kit that
/// cannot be turned to the way the wall runs is answered with the message of its refusal.
///
/// The solvers `turns` and `beside` build the forms and lower none of them, so that a solve depends
/// on the registry only by what its kit turns: `turns` reads the kit of its `probe`, and `beside`
/// that of the element its `pair` names.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("has_surface"),
            List.of(new Name("probe")),
            (problem, _) -> {
              var kit = problem.element().kit(new Name("kit"));
              return solution(kit.hasSurface(new Name("stone")) ? "partial" : "whole");
            }));
    registry.solver(
        new SolverDeclaration(
            new Name("fallback"),
            List.of(new Name("probe")),
            (problem, _) -> {
              var kit = problem.element().kit(new Name("kit"));
              try {
                return solution(
                    kit.surface(new Name("stone")).nearest(new Rational(1, 2)).difference());
              } catch (IllegalStateException missing) {
                return solution("fallback");
              }
            }));
    registry.solver(
        new SolverDeclaration(
            new Name("whole"),
            List.of(new Name("wall")),
            (problem, _) ->
                solution(
                    problem
                        .element()
                        .kit(new Name("kit"))
                        .wholeSurface(new Name("stone"))
                        .nearest(new Rational(3, 2))
                        .difference())));
    registry.solver(
        new SolverDeclaration(
            new Name("height"),
            List.of(new Name("probe")),
            (problem, _) -> {
              var surface = problem.element().kit(new Name("kit")).surface(new Name("stone"));
              var answer = surface.nearest(new Rational(1, Long.MAX_VALUE - 1));
              return solution(answer.difference());
            }));
    registry.solver(
        new SolverDeclaration(
            new Name("copy"), List.of(new Name("wall")), (problem, _) -> copy(problem, false)));
    registry.solver(
        new SolverDeclaration(
            new Name("guarded"), List.of(new Name("wall")), (problem, _) -> copy(problem, true)));
    registry.solver(
        new SolverDeclaration(
            new Name("sample"), List.of(new Name("sample")), (problem, _) -> sample(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("plain"),
            List.of(new Name("wall")),
            (problem, _) -> solution(problem.element().kit(new Name("kit")).name().text())));
    registry.solver(
        new SolverDeclaration(
            new Name("rename"), List.of(new Name("wall")), (problem, _) -> rename(problem)));
    registry.solver(
        new SolverDeclaration(
            new Name("cells"),
            List.of(new Name("wall"), new Name("probe")),
            (problem, _) -> solution(answer(problem))));
    registry.solver(
        new SolverDeclaration(
            new Name("turns"),
            List.of(new Name("probe")),
            (problem, _) -> solution(turned(problem.element()))));
    registry.solver(
        new SolverDeclaration(
            new Name("beside"),
            List.of(new Name("pair")),
            (problem, _) ->
                solution(turned(problem.named(problem.element().element(new Name("beside")))))));
  }

  /// Reads the original wall's reference before proposing a second wall.
  private static Solution copy(Problem problem, boolean guarded) {
    if (guarded) problem.requireUnused(new Name("second"));
    var kit = Member.kitFile(new Name("kit"));
    reject(problem, Member.optional(kit));
    reject(problem, Member.kitFile(new Name("unknown")));
    reject(problem, Member.solvedDataFile(new Name("answer")));
    String reference = problem.kitReference(kit).orElseThrow();
    return repeat(reference, answer(problem));
  }

  /// A bad declaration must fail before it can contribute a question.
  private static void reject(Problem problem, Member member) {
    try {
      problem.kitReference(member);
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new IllegalStateException("accepted a different declaration");
  }

  /// Tries to replace the reference just read with another name for identical bytes.
  private static Solution rename(Problem problem) {
    var kit = Member.kitFile(new Name("kit"));
    var reference = problem.kitReference(kit).orElseThrow();
    var edit = new DesignEdit.Members(List.of(Edit.string(kit.name(), "kits/copy.aekit")));
    return new Solution(
        new Name("answer"),
        ByteBuffer.wrap(reference.getBytes(StandardCharsets.UTF_8)),
        "Built",
        List.of(),
        List.of(),
        List.of(edit));
  }

  /// Reads an omitted member twice and a second one with no default.
  private static Solution sample(Problem problem) {
    var kit = Member.optional(Member.kitFile(new Name("kit")));
    var extra = Member.optional(Member.kitFile(new Name("extra")));
    String reference = problem.kitReference(kit).orElseThrow();
    if (problem.kitReference(extra).isPresent()) throw new IllegalStateException("extra kit");
    if (!problem.kitReference(kit).orElseThrow().equals(reference)) {
      throw new IllegalStateException("different kit");
    }
    return repeat(reference, problem.element().kitOrDefault(kit).name().text());
  }

  /// The second wall uses the same kit in a different directory.
  private static Solution repeat(String reference, String answer) {
    var wall =
        new DesignEdit.NewElement(
            "fixture.kitsolve",
            new Name("wall"),
            new Name("second"),
            List.of(
                Edit.string(new Name("kit"), reference),
                new Edit(new Name("from"), "{ min = [1, 0, 8] max = [1, 0, 8] }"),
                new Edit(new Name("to"), "{ min = [5, 0, 8] max = [5, 0, 8] }")),
            Optional.of("more/walls.ae"));
    return new Solution(
        new Name("answer"),
        ByteBuffer.wrap(answer.getBytes(StandardCharsets.UTF_8)),
        "Built",
        List.of(),
        List.of(),
        List.of(wall));
  }

  private static Solution solution(String answer) {
    return new Solution(
        new Name("answer"),
        ByteBuffer.wrap(answer.getBytes(StandardCharsets.UTF_8)),
        "Built",
        List.of());
  }

  private static String turned(Element element) {
    try {
      Walls.forms(element);
      return "turned\n";
    } catch (LoweringRefusal refusal) {
      return "refusal " + refusal.getMessage() + "\n";
    }
  }

  private static String answer(Problem problem) {
    try {
      return switch (problem.lower(Walls.forms(problem.element()))) {
        case Lowered lowered -> cells(lowered);
        case LoweringRefused refused -> "refused " + refused.causes() + "\n";
      };
    } catch (LoweringRefusal refusal) {
      return "refusal " + refusal.getMessage() + "\n";
    }
  }

  private static String cells(Lowered lowered) {
    return lowered.cells().entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .map(cell -> line(cell.getKey(), cell.getValue()))
        .collect(Collectors.joining());
  }

  private static String line(Position at, LoweredCell cell) {
    String properties =
        cell.state().properties().entrySet().stream()
            .map(property -> " " + property.getKey() + "=" + property.getValue())
            .collect(Collectors.joining());
    return at.x() + " " + at.y() + " " + at.z() + " " + cell.state().block() + properties + "\n";
  }
}
