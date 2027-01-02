package org.assemblyengine.cli;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.AuthoringParts;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.PartsLoad;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.CheckedInputs;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.ToolBinding;

/// One solver and its problem pinned to the same retained binding and generation.
record WorkerSolve(
    ToolBinding binding, Catalog catalog, OfferedSolver solver, WorkerProblem problem) {
  WorkerSolve {
    problem.forSolver(solver);
  }

  /// The common captured generation, before resolving a requested target or solver.
  ///
  /// @param unloaded the findings of the parts that kept the catalog from loading
  record Capture(
      ToolBinding binding,
      CapturedSolverInputs inputs,
      Optional<Catalog> catalog,
      List<Finding> unloaded) {}

  /// The selected solver or the first refusal before a job may be allocated.
  sealed interface Selection {
    /// A complete problem and registered solver.
    record Ready(WorkerSolve solve) implements Selection {}

    /// The first condition that prevents starting the job.
    record Refused(Cause cause) implements Selection {}

    /// The parts cannot be loaded, which says more than any refusal of the solver would: with no
    /// part loaded there is no solver to look for.
    record Unloaded(List<Finding> findings) implements Selection {}
  }

  /// Resolves a standalone request against one retained checkpoint.
  static Selection select(JsonObject checkpoint, String component, Name solver, String target)
      throws IOException {
    return select(checkpoint, StaleOverlay.NONE, component, solver, target);
  }

  /// Resolves a request of a run that solves every pending element, against the checkpoint with the
  /// proposals of the run's earlier jobs standing in place of the accepted solved files.
  static Selection select(
      JsonObject checkpoint, StaleOverlay overlay, String component, Name solver, String target)
      throws IOException {
    var captured = validate(checkpoint);
    if (captured.isEmpty()) return new Selection.Refused(Cause.INCOMPLETE_CAPTURE);
    return select(captured.orElseThrow(), overlay, component, solver, target);
  }

  /// Applies this job's overlay independently of the input checked for the run.
  static Selection select(
      Capture checked, StaleOverlay overlay, String component, Name solver, String target) {
    var capture = overlaid(checked, overlay);
    var binding = capture.binding();
    var element =
        binding.facts().elements().stream()
            .filter(value -> value.name().equals(target) && !value.component().equals("kernel"))
            .findFirst();
    var problem = element.flatMap(value -> problem(capture, value));
    var kind =
        element.flatMap(value ->
            binding.metadata().orElseThrow().kinds().stream()
                .filter(candidate -> candidate.component().equals(value.component()))
                .filter(candidate -> candidate.name().equals(value.kind()))
                .findFirst());
    if (element.isPresent()
        && (problem.isEmpty() || kind.isEmpty() || kind.orElseThrow().solved().isEmpty())) {
      return new Selection.Refused(Cause.INCOMPLETE_CAPTURE);
    }

    var registered = loadCatalog(capture);
    if (!registered.unloaded().isEmpty()) return new Selection.Unloaded(registered.unloaded());
    var offered =
        registered
            .catalog()
            .flatMap(catalog -> catalog.solver(component, solver))
            .filter(_ -> binding.facts().load().orElseThrow().uses().contains(component));
    if (offered.isEmpty()) return new Selection.Refused(Cause.UNKNOWN_SOLVER);
    if (element.isEmpty()) return new Selection.Refused(Cause.UNKNOWN_ELEMENT);
    var selected = element.orElseThrow();
    if (!offered.orElseThrow().declaration().kinds().contains(new Name(selected.kind()))) {
      return new Selection.Refused(Cause.WRONG_KIND);
    }
    if (binding.metadata().orElseThrow().libraries().keySet().stream()
        .anyMatch(root -> selected.start().path().startsWith(root + "/"))) {
      return new Selection.Refused(Cause.LOCKED_LIBRARY);
    }
    return new Selection.Ready(
        new WorkerSolve(
            binding,
            registered.catalog().orElseThrow(),
            offered.orElseThrow(),
            problem.orElseThrow()));
  }

  private static Capture overlaid(Capture capture, StaleOverlay overlay) {
    return new Capture(
        overlay.apply(capture.binding()), capture.inputs(), capture.catalog(), capture.unloaded());
  }

  /// Validates and loads the common captured generation before resolving a target.
  static Optional<Capture> capture(JsonObject checkpoint) throws IOException {
    var validated = validate(checkpoint);
    return validated.isEmpty()
        ? Optional.empty()
        : Optional.of(loadCatalog(validated.orElseThrow()));
  }

  /// A retained checkpoint that reads, with the capture a solver takes from it when it holds what
  /// one reads.
  record Checked(ToolBinding binding, Optional<Capture> capture) {}

  /// Validates retained material without registering its authoring parts.
  static Optional<Capture> validate(JsonObject checkpoint) throws IOException {
    return read(checkpoint).flatMap(Checked::capture);
  }

  /// Reads a retained checkpoint and validates what a solver takes from it; empty when it does not
  /// read.
  static Optional<Checked> read(JsonObject checkpoint) throws IOException {
    return prepare(checkpoint).map(prepared -> new Checked(prepared.binding(), prepared.fresh()));
  }

  /// The immutable binding and the checked inputs from which each job gets fresh registrations.
  record Prepared(ToolBinding binding, Optional<CheckedInputs> inputs) {
    Optional<Capture> fresh() {
      return inputs
          .flatMap(CheckedInputs::fresh)
          .map(value -> new Capture(binding, value, Optional.empty(), List.of()));
    }
  }

  /// Checks one full checkpoint before allowing any of its authoring code to run.
  static Optional<Prepared> prepare(JsonObject checkpoint) throws IOException {
    // The recipe, the world check and the solver's world all read the captured snapshot, and a
    // large one costs gigabytes for each decode.
    return Engine.sharingDecodedSnapshots(() -> readShared(checkpoint));
  }

  /// Reads a checkpoint while the reads of its snapshot share one decode.
  private static Optional<Prepared> readShared(JsonObject checkpoint) throws IOException {
    ToolBinding binding;
    try {
      binding = ToolBinding.read(checkpoint);
    } catch (IllegalArgumentException | IllegalStateException invalid) {
      return Optional.empty();
    }
    return Optional.of(new Prepared(binding, captured(binding)));
  }

  /// The capture of a binding, empty when it lacks what a solver reads.
  private static Optional<CheckedInputs> captured(ToolBinding binding) throws IOException {
    if (!binding.capturedSourcesValid()
        || binding.metadata().isEmpty()
        || binding.facts().load().isEmpty()
        || binding.facts().authoring().isEmpty()) return Optional.empty();
    var constraints = binding.facts().authoring().orElseThrow().constraints();
    if (constraints.isEmpty() || constraints.orElseThrow().world().isEmpty()) {
      return Optional.empty();
    }
    return CheckedInputs.read(
        binding.facts().load().orElseThrow(),
        binding.metadata().orElseThrow(),
        constraints.orElseThrow());
  }

  /// Registers the parts of a validated capture.
  static Capture loadCatalog(Capture capture) {
    var metadata = capture.binding().metadata().orElseThrow();
    var load =
        AuthoringParts.load(
            capture.inputs().parts(),
            metadata.kinds(),
            metadata.registeredAspects(),
            metadata.sockets());
    List<Finding> unloaded =
        switch (load) {
          case PartsLoad.Loaded _ -> List.of();
          case PartsLoad.Refused refused -> refused.findings();
          case PartsLoad.Threw threw -> List.of(threw.finding());
        };
    return new Capture(capture.binding(), capture.inputs(), WorkerLists.captured(load), unloaded);
  }

  /// Prepares a solve without reading the site's current files.
  static Optional<WorkerSolve> prepare(JsonObject checkpoint, String targetName, Name solverName)
      throws IOException {
    var captured = capture(checkpoint);
    if (captured.isEmpty()) return Optional.empty();
    Capture capture = captured.orElseThrow();
    ToolBinding binding = capture.binding();
    var selected =
        binding.facts().elements().stream()
            .filter(element -> element.name().equals(targetName))
            .toList();
    if (selected.size() != 1) return Optional.empty();
    EditorResult.Element target = selected.getFirst();
    var load = binding.facts().load().orElseThrow();
    if (!load.uses().contains(target.component())) return Optional.empty();
    var problem = problem(capture, target);
    var solver =
        capture.catalog().flatMap(catalog -> catalog.solver(target.component(), solverName));
    if (problem.isEmpty()
        || solver.isEmpty()
        || !solver.orElseThrow().declaration().kinds().contains(new Name(target.kind()))) {
      return Optional.empty();
    }
    return Optional.of(
        new WorkerSolve(
            binding, capture.catalog().orElseThrow(), solver.orElseThrow(), problem.orElseThrow()));
  }

  /// Adapts the selected element and its directly named elements from this capture.
  static Optional<WorkerProblem> problem(Capture capture, EditorResult.Element target) {
    var inputs = capture.inputs();
    return WorkerProblem.create(capture.binding(), target, inputs.world(), inputs.physicalCheck())
        .map(problem -> problem.within(inputs));
  }
}
