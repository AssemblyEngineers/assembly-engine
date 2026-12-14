package org.assemblyengine.cli;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ToolBinding;

/// A live solve request before binding it to a checkpoint or loading any authoring parts.
record WorkerJobStart(String component, String solver, ToolRequest.Target target) {
  /// An absent target can still be refused as an unknown solver after catalog registration.
  record Captured(
      WorkerSolve.Capture solve, ToolProjection projection, Optional<WorkerSolveTarget> target) {
    ToolBinding binding() {
      return solve.binding();
    }
  }

  /// The solver and tool entry points use the same wire format for element positions.
  static Optional<WorkerJobStart> read(JsonObject message) {
    if (!(message.members().get("params") instanceof JsonObject params)
        || !(params.members().get("solver") instanceof JsonString solver)) {
      return Optional.empty();
    }
    var translated = new LinkedHashMap<>(params.members());
    translated.put("tool", solver);
    return ToolRequest.read("ae/tool/begin", new JsonObject(translated))
        .filter(ToolRequest.Begin.class::isInstance)
        .map(ToolRequest.Begin.class::cast)
        .map(begin -> new WorkerJobStart(begin.component(), begin.tool(), begin.target()));
  }

  /// A target with an incomplete problem invalidates the capture before any authoring code runs.
  Optional<Captured> capture(WorkerCheckpoint checkpoint) throws IOException {
    var validated = WorkerSolve.validate(checkpoint.contents());
    var projected = ToolProjection.from(checkpoint.load().current().initialization());
    if (validated.isEmpty() || projected.isEmpty()) return Optional.empty();
    var capture = validated.orElseThrow();
    var projection = projected.orElseThrow();
    var element = WorkerBinding.target(capture.binding(), projection, target);
    var selected =
        element.flatMap(value ->
            WorkerSolve.problem(capture, value)
                .map(problem -> new WorkerSolveTarget(value, problem)));
    if (element.isPresent() && selected.isEmpty()) return Optional.empty();
    return Optional.of(new Captured(capture, projection, selected));
  }

  /// The resolved element and snapshot name the same job across recompiles of the same inputs.
  String jobId(WorkerCheckpoint checkpoint, String element) {
    return Fingerprint.of(
            new JsonObject(
                Map.of(
                    "component", new JsonString(component),
                    "solver", new JsonString(solver),
                    "element", new JsonString(element),
                    "snapshot", new JsonString(checkpoint.snapshot()),
                    "serve", new JsonInteger(checkpoint.load().serve()))))
        .digits();
  }
}
