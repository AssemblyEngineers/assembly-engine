package org.assemblyengine.cli;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.ToolBinding;

/// An element whose solve problem is complete in the captured generation.
record WorkerSolveTarget(EditorResult.Element element, WorkerProblem problem) {
  /// Looks up the declaration by component as well as kind in the captured metadata.
  static Optional<EditorResult.Kind> declaredKind(
      ToolBinding binding, EditorResult.Element element) {
    return binding.metadata().orElseThrow().kinds().stream()
        .filter(value ->
            value.component().equals(element.component()) && value.name().equals(element.kind()))
        .findFirst();
  }

  boolean accepts(OfferedSolver solver) {
    return solver.declaration().kinds().contains(new Name(element.kind()));
  }

  boolean locked(ToolBinding binding) {
    String path = element.start().path();
    return binding.metadata().orElseThrow().libraries().keySet().stream()
        .anyMatch(root -> path.startsWith(root + "/"));
  }

  /// Both worker entry points give the solver the declared data files in name order.
  static List<Name> orderedMembers(Set<String> members) {
    return members.stream().sorted().map(Name::new).toList();
  }
}
