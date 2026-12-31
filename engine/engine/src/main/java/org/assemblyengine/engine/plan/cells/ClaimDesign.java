package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;

/// The result of checking and lowering one design, before ownership, rules or publication.
public record ClaimDesign(
    CellPlanner.SiteInput input,
    CellPlanner.Stored stored,
    FamilyDeclarations families,
    Conditions conditions,
    Map<String, Map<String, SolveState>> solved) {

  /// A candidate must either supply complete evidence or stop the entire comparison.
  public static final class Refusal extends IOException {
    private static final long serialVersionUID = 1L;

    /// Keep the finding code and the assembly or path that requires attention together.
    public Refusal(String message) {
      super(message);
    }
  }

  /// An absent optional member can still lower successfully. A lowerer waiting for it cannot
  /// establish absence of a claim.
  public ClaimDesign requireFresh(OpenedWorld view) throws Refusal {
    for (var element : input.lowered()) {
      if (!(element instanceof Lowered.Unresolved refused)) continue;
      if (refused.causes().contains(Cause.UNKNOWN_GROUND)) {
        throw new Refusal(
            "AE4407 "
                + refused.element().place().path()
                + " "
                + view.scope().qualify(refused.element().name())
                + " has unknown_ground. "
                + "Capture the missing ground before checking claims.");
      }
      var members = solved.getOrDefault(element.element().name(), Map.of());
      for (var member : members.entrySet()) {
        if (member.getValue() == SolveState.STALE
            || member.getValue() == SolveState.INVALID
            || (member.getValue() == SolveState.ABSENT
                && refused.causes().contains(Cause.ABSENT))) {
          throw refresh(
              view, view.scope().qualify(element.element().name()) + "." + member.getKey());
        }
      }
      if (refused.causes().contains(Cause.ABSENT)
          || refused.causes().contains(Cause.STALE)
          || refused.causes().contains(Cause.INVALID)) {
        throw refresh(view, view.scope().qualify(element.element().name()));
      }
    }
    return this;
  }

  private static Refusal refresh(OpenedWorld view, String target) {
    return new Refusal(
        "AE4403 " + view.assembly() + " needs a current solution. Solve " + target + ".");
  }
}
