package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.language.AssemblyCommands;
import org.assemblyengine.engine.plan.cells.ClaimComposition.Comparison;
import org.assemblyengine.engine.plan.cells.ClaimComposition.Issue;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.SupportCondition;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.physics.PhysicsRules;

/// Read the proposed built view, including restores and cells the plan does not write. A finished
/// foreign design can explain a missing support but cannot supply it.
final class ClaimSupports {
  private final ClaimCoverage.Projection projection;
  private final ClaimDesign design;
  private final Map<Position, Comparison> comparisons;
  private final Map<Position, Result> intended = new TreeMap<>();

  /// Collect possible remedies from the finished design independently of the built view.
  ClaimSupports(
      ClaimCoverage.Projection projection,
      ClaimDesign design,
      Map<Position, Comparison> comparisons) {
    this.projection = projection;
    this.design = design;
    this.comparisons = comparisons;
    comparisons.forEach((at, comparison) ->
        comparison.row().intended().ifPresent(result -> intended.put(at, result)));
  }

  /// Only a surviving visible dependent or share needs support now.
  List<Issue> check(ClaimComposition composition, PlanRow row) {
    if (row.after().flatMap(State::legacy).isPresent()) return earlier(row);
    return composition.missingSupports(
        row, this::built, (claim, at, content) -> accepts(row, claim, at, content), intended);
  }

  /// An earlier request gives possible dependencies for the whole unit. A change of any such input
  /// needs a refresh from the dependent's assembly before it can be proved safe.
  private List<Issue> earlier(PlanRow row) {
    var issues = new ArrayList<Issue>();
    var name = owner(row.after().orElseThrow()).orElseThrow();
    var acting = projection.acting();
    for (var at : projection.earlierSupports(row.at()).stream().sorted().toList()) {
      var neighbor = Objects.requireNonNull(comparisons.get(at));
      if (unchanged(neighbor)) continue;
      issues.add(
          new Issue(
              "AE4409",
              name,
              name
                  + " at "
                  + acting.dimension()
                  + " "
                  + row.at()
                  + " depends on support at "
                  + at
                  + ". Apply "
                  + ClaimComposition.assembly(name)
                  + " again before changing it in "
                  + acting.assembly()
                  + ", or remove "
                  + name
                  + " first. "
                  + AssemblyCommands.planAndApply(ClaimComposition.assembly(name))));
    }
    return issues;
  }

  /// A position without a write keeps its observed block, including any game change.
  private Content built(Position at) {
    var comparison = Objects.requireNonNull(comparisons.get(at));
    return comparison.writes() ? comparison.built() : comparison.snapshot();
  }

  /// An unmodified support still needs a snapshot that agrees with its recorded content.
  private static boolean drifted(Comparison neighbor) {
    return neighbor
        .row()
        .before()
        .filter(state -> !agrees(state.result().content(), neighbor.snapshot()))
        .isPresent();
  }

  /// A handover can invalidate a same-owner exception even without a block write.
  private static boolean unchanged(Comparison neighbor) {
    return !drifted(neighbor)
        && agrees(neighbor.snapshot(), neighbor.built())
        && neighbor
            .row()
            .before()
            .flatMap(ClaimSupports::owner)
            .equals(neighbor.row().after().flatMap(ClaimSupports::owner));
  }

  /// Ignore a game change only when checking drift. The dependent's actual block alternatives,
  /// sturdy faces and ownership requirements still apply to the support it will use.
  private static boolean agrees(Content expected, Content found) {
    return expected.equals(found)
        || ContentEquality.gameChange(found, expected) != ContentEquality.GameChange.NONE;
  }

  /// A hidden contribution has never proved that this support suffices for its placement.
  private boolean alreadySupported(PlanRow dependent, Contribution claim) {
    var name = claim.setter().name();
    if (drifted(Objects.requireNonNull(comparisons.get(dependent.at())))) return false;
    return dependent
        .before()
        .filter(state -> state.claims().contains(claim))
        .filter(state ->
            owner(state).filter(name::equals).isPresent()
                || state.result().coOwners().contains(name))
        .isPresent();
  }

  /// Only the dependent's own evidence can authorize a new support. Older records prove just the
  /// unchanged input of a previously visible dependent.
  private boolean accepts(
      PlanRow dependent, Contribution claim, Position support, Content content) {
    var at = dependent.at();
    var neighbor = Objects.requireNonNull(comparisons.get(support));
    if (drifted(neighbor)) return false;
    var registry = design.stored().registry();
    var block = claim.setter().content();
    var family = registry.blocks().get(block.block());
    if (family == null || !registry.blocks().containsKey(content.block())) return false;
    if (claim.conditions().isEmpty()) {
      return alreadySupported(dependent, claim)
          && unchanged(neighbor)
          && validEarlierSupport(at, block, support, content);
    }
    var next = neighbor.row().after().flatMap(ClaimSupports::owner);
    for (var condition : claim.conditions()) {
      if (!CellPrediction.step(at, condition.side()).equals(support)) continue;
      if (condition.sameOwner() && next.filter(claim.setter().name()::equals).isPresent()) continue;
      if (!meets(condition, content)) return false;
    }
    return true;
  }

  /// Preserve the physical check for a previously visible placement even when its older receipt can
  /// only prove that the input is unchanged.
  private boolean validEarlierSupport(
      Position at, Content block, Position support, Content content) {
    var registry = design.stored().registry();
    if (!PhysicsRules.free(registry, content)) return true;
    var family = Objects.requireNonNull(registry.blocks().get(block.block()));
    var trait = family.traits().supportOf(block.properties());
    if (trait.filter(side -> CellPrediction.step(at, side).equals(support)).isPresent())
      return false;
    var physics = design.families().physics().get(block.block());
    return physics == null
        || physics.role() != Physics.Role.FALLS
        || !CellPrediction.step(at, Registry.Direction.DOWN).equals(support);
  }

  /// Evaluate the content alternatives after ruling out the same-owner exception.
  private boolean meets(SupportCondition condition, Content content) {
    var registry = design.stored().registry();
    if (condition.nonFree()) return !PhysicsRules.free(registry, content);
    if (condition.blocks().contains(content.block())) return true;
    var face = new Connection.Neighbor.Sturdy(CellPrediction.opposite(condition.side()));
    return condition.sturdy() && face.matches(content, registry);
  }

  /// Same-owner exceptions depend on the primary owner at the support.
  private static Optional<String> owner(State state) {
    return state.result().owner().map(owner -> owner.element());
  }
}
