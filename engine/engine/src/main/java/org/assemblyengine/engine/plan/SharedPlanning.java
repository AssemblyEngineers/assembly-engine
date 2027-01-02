package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.language.AssemblyCommands;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimPlan;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.extension.api.space.Position;

/// Command results for a selected assembly. The checked comparison supplies the review, including
/// diagnostics that the ordinary plan findings cannot represent.
final class SharedPlanning {
  private SharedPlanning() {}

  /// Distinguish a blocking plan from a refusal to produce or read one.
  sealed interface Response permits Preview, Published, Checked, Refused {}

  /// The prospective ID identifies the bytes under review. Only a published plan can be applied.
  record Preview(String planId, List<Finding> findings, Review review, Set<Finding> unchanged)
      implements Response {}

  /// The published directory and the review of the comparison that produced it.
  record Published(Planned plan, Review review) implements Response {}

  /// A verified directory can still contain a blocking plan.
  record Checked(PlanReading.Accepted plan, String next) implements Response {}

  /// Preserve the reader's diagnosis and any original design findings.
  record Refused(String message, List<Finding> findings, Optional<String> path)
      implements Response {}

  /// Keep the design winner alongside the proposed built result. A final release restores the
  /// original without assigning a new owner.
  record Proposal(Position at, Optional<Result> intended, Optional<Result> built) {}

  /// Writes and confirmations describe the transaction. Take-outs count visible deletions only.
  record Review(
      String dimension,
      boolean blocking,
      List<ClaimPlan.Finding> findings,
      List<String> unplannedAssemblies,
      SortedMap<String, Integer> takeOuts,
      List<PlanCell> cells,
      List<Proposal> proposals,
      String next) {}

  /// Compute the prospective ID without publishing a plan, coverage or protections.
  static Response preview(
      Planner planner, DigestPrefix snapshot, DigestPrefix registry, OptionalInt stage)
      throws IOException {
    return respond(() -> {
      var comparison = planner.previewShared(snapshot, registry, stage);
      var files = comparison.files();
      var next = planCommand(comparison, stage);
      return new Preview(
          files.planId(),
          files.findings(),
          review(comparison, next),
          comparison.local().unchanged());
    });
  }

  /// Use the published ID only after the checked comparison has been installed or renewed.
  static Response publish(
      Planner planner,
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      Runnable beforeWrite)
      throws IOException {
    return respond(() -> {
      var published =
          planner.publishShared(snapshot, registry, stage, beforeWrite, FileDurability.SYSTEM);
      var plan = published.plan();
      var comparison = published.comparison();
      var next = comparison.blocking() ? planCommand(comparison, stage) : apply(plan.planId());
      return new Published(plan, review(comparison, next));
    });
  }

  /// Check the directory and coverage, or also check the selected request against current history.
  static Response check(OpenedWorld world, String id, OptionalInt stage) throws IOException {
    return respond(() -> {
      var checked =
          stage.isPresent()
              ? Planner.preflightShared(world, id, stage.getAsInt())
              : Planner.readShared(world, id);
      var plan = checked.plan();
      var next = plan.blocking() ? AssemblyCommands.plan(world.assembly()) : apply(plan.planId());
      return new Checked(plan, next);
    });
  }

  /// A failed header or receipt check is a refusal. Unrelated I/O errors still propagate.
  private static Response respond(ScopedValue.CallableOp<Response, IOException> operation)
      throws IOException {
    try {
      return operation.call();
    } catch (ClaimDesign.Refusal refusal) {
      return new Refused(
          Objects.requireNonNull(refusal.getMessage()), refusal.findings(), refusal.path());
    } catch (WorldView.Invalid invalid) {
      return new Refused(
          invalid.path() + " " + invalid.getMessage(),
          invalid.finding().stream().toList(),
          Optional.of(invalid.path()));
    } catch (PendingOperation.InvalidReceipt invalid) {
      return new Refused(invalid.reason(), List.of(), Optional.of(invalid.path()));
    }
  }

  /// The stage limit affects the prospective plan ID.
  private static String planCommand(Planner.SharedPlan comparison, OptionalInt stage) {
    var command = AssemblyCommands.plan(comparison.claims().acting().assembly());
    return stage.isPresent() ? command + " --stage " + stage.getAsInt() : command;
  }

  /// A support read repeated in a later stage must not duplicate a proposed change.
  private static Review review(Planner.SharedPlan comparison, String next) {
    var claims = comparison.claims();
    var world = claims.acting();
    var proposals =
        SharedCells.comparisons(claims.rows()).stream()
            .filter(row -> !row.before().equals(row.after()) || row.intended().isPresent())
            .map(SharedPlanning::proposal)
            .toList();
    return new Review(
        world.dimension(),
        comparison.blocking(),
        claims.findings(),
        comparison.unplannedCandidates(),
        claims.takeOuts(),
        claims.cells(),
        proposals,
        next);
  }

  /// A finished design alone can supply a winner without proposing a built block.
  private static Proposal proposal(PlanRow row) {
    var built =
        row.after()
            .map(State::result)
            .or(() ->
                row.before()
                    .map(before -> new Result(before.original(), Optional.empty(), List.of())));
    return new Proposal(row.at(), row.intended(), built);
  }

  private static String apply(String id) {
    return AssemblyCommands.APPLY.replace("<plan>", id);
  }
}
