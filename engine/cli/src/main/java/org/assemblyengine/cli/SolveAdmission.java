package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;

/// Admits a standalone solve without treating its stale result as a healthy plan.
final class SolveAdmission {
  private static final Set<Code> PLAN_ONLY =
      Set.of(
          Code.PHYSICAL_UNCARRIED_SPAN,
          Code.PHYSICAL_COMPONENT,
          Code.PHYSICAL_FALLING,
          Code.PHYSICAL_LEAF,
          Code.PHYSICAL_SEAM,
          Code.PHYSICAL_SUPPORT,
          Code.RULE_FINISHED,
          Code.PLAN_SUPPORT,
          Code.PLAN_STILL_BUILT,
          Code.PLAN_POST);

  private SolveAdmission() {}

  /// Starting a standalone solver and verifying an offer have different protection rules.
  private enum Mode {
    START,
    REVIEW
  }

  /// Decides from the compile alone, retaining all original findings for a refusal. Which element
  /// is solved plays no part: a solve elsewhere that still waits spoils nothing in this one, and a
  /// site with several stale elements has to be solved one at a time.
  static boolean admits(EditorResult compile) {
    return refusals(compile, Mode.START).isEmpty();
  }

  /// Keep decisive findings in compile order, skipping pending solves and the dependencies they
  /// explain.
  private static List<Finding> refusals(EditorResult compile, Mode mode) {
    var failures = new ArrayList<Finding>();
    var dependencies = new ArrayList<Finding>();
    boolean waits = false;
    for (var diagnostic : compile.findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      if (stopsOnlyThePlan(diagnostic.finding())) continue;
      // A changed allowance can block the plan while the guarded box answer stays current;
      // other cell failures still refuse the review.
      if (mode == Mode.REVIEW
          && diagnostic.finding().code() == Code.PLAN_CELLS
          && diagnostic.finding().cause() == Cause.PROTECTED) continue;
      if (!(diagnostic.finding() instanceof Finding.Named named)) {
        failures.add(diagnostic.finding());
      } else if (waitsForSolve(named, compile)) {
        waits = true;
      } else if (named.code() != Code.LOWERING
          || named.cause() != Cause.DEPENDENCY
          || named.propagation() == Finding.Propagation.NONE) {
        failures.add(named);
      } else {
        dependencies.add(named);
      }
    }

    // A propagated dependency ends at another blocking finding, and this loop has judged each. One
    // that reaches no finding a solve clears has nothing to be admitted over.
    return !waits && failures.isEmpty() ? dependencies : failures;
  }

  /// A guarded review must still be admissible at each prefix. Attribute a damaged answer to its
  /// own element and member even when another job triggered the check.
  static void check(EditorResult compile) {
    var refused = refusals(compile, Mode.REVIEW);
    if (refused.isEmpty()) return;
    var reasons = refused.stream().map(finding -> reason(compile, finding)).toList();
    throw new IllegalArgumentException(String.join(" ", reasons));
  }

  /// The catalog names the element. The bound members also identify each unreadable file.
  private static String reason(EditorResult compile, Finding finding) {
    String message = finding.message();
    if (finding instanceof Finding.Named named
        && named.code() == Code.SOLVED_DATA
        && named.cause() == Cause.INVALID) {
      var element = SolveChanges.element(compile, named.name());
      var paths =
          element.solved().entrySet().stream()
              .filter(member -> member.getValue() == EditorResult.SolveState.INVALID)
              .map(member -> WorkerResult.destination(named.name(), member.getKey()))
              .sorted(CodePointOrder.INSTANCE)
              .toList();
      if (!paths.isEmpty()) message += " " + String.join(", ", paths);
    }
    return message;
  }

  /// Whether a blocking finding is about the finished plan, which blocks the plan and not a solve.
  /// Each judges what would stand once the plan is applied: a deck that nothing carries, a
  /// component with no support, a block that would fall, a leaf that would decay, a seam with
  /// nothing to meet, a cell with nothing to lean on, a block whose support the plan writes without
  /// writing the block, a deleted element whose blocks would stay without a record, or a wall whose
  /// post the game may change. No solver reads that result, and the solve may be what removes the
  /// finding, or what the take-out of the deleted element waits for. `AE4162` judges it too and is
  /// not here, since a compile that finds it reports nothing else, and what else would refuse the
  /// solve is then unknown.
  static boolean stopsOnlyThePlan(Finding finding) {
    return PLAN_ONLY.contains(finding.code());
  }

  /// Matches a stale or absent solve the element waits for, or the exact legacy lowerer reason of
  /// an element that has solved data.
  private static boolean waitsForSolve(Finding.Named finding, EditorResult compile) {
    if (finding.code() == Code.SOLVED_DATA) return finding.pendingSolve();
    return finding.code() == Code.LOWERING
        && finding.cause() == Cause.REFUSED
        && finding.reason().equals("re-solve " + WorkerBinding.local(finding.name()))
        && hasSolvedData(finding.name(), compile);
  }

  /// Checks the kind's declaration as well as the presence of a bound solved-data value.
  private static boolean hasSolvedData(String name, EditorResult compile) {
    if (compile.bound().isEmpty() || compile.metadata().isEmpty()) return false;
    var bound = compile.bound().orElseThrow();
    if (bound.authoring().isEmpty()) return false;

    var files = bound.authoring().orElseThrow().files().getOrDefault(name, Map.of());
    var kinds = compile.metadata().orElseThrow().kinds();
    return bound.elements().stream()
        .filter(element -> element.name().equals(name))
        .anyMatch(element ->
            kinds.stream()
                .filter(kind ->
                    kind.component().equals(element.component())
                        && kind.name().equals(element.kind()))
                .flatMap(kind -> kind.solved().orElse(Set.of()).stream())
                .anyMatch(files::containsKey));
  }
}
