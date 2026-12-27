package org.assemblyengine.cli;

import java.util.Map;
import java.util.Set;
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

  /// Decides from the compile alone, retaining all original findings for a refusal. Which element
  /// is solved plays no part: a solve elsewhere that still waits spoils nothing in this one, and a
  /// site with several stale elements has to be solved one at a time.
  static boolean admits(EditorResult compile) {
    boolean blocked = false;
    boolean waits = false;
    for (var diagnostic : compile.findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      if (stopsOnlyThePlan(diagnostic.finding())) continue;
      blocked = true;
      if (!(diagnostic.finding() instanceof Finding.Named named)) return false;
      if (waitsForSolve(named, compile)) {
        waits = true;
      } else if (named.code() != Code.LOWERING
          || named.cause() != Cause.DEPENDENCY
          || named.propagation() == Finding.Propagation.NONE) {
        return false;
      }
    }

    // A propagated dependency ends at another blocking finding, and this loop has judged each. One
    // that reaches no finding a solve clears has nothing to be admitted over.
    return !blocked || waits;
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
        && finding.reason().equals("re-solve " + finding.name())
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
