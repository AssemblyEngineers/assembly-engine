package org.assemblyengine.cli;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.solve.StaleOrder;
import org.assemblyengine.engine.solve.ValueEvidence;
import org.assemblyengine.engine.solve.ValueQueries;

/// Fold still-authorized observations from every member into the existing element graph.
final class ValueOrder {
  private ValueOrder() {}

  /// A design edit cannot use a value and invalidate its producer in that same offer.
  static void checkEdit(EditorResult before, EditorResult after, JsonObject facts) {
    var edited = DesignOffer.Retained.read(facts);
    if (edited.isEmpty()) return;
    var records = (JsonArray) Objects.requireNonNull(facts.members().get("publishedValues"));
    for (var row : records.elements()) {
      var evidence = ValueEvidence.read(row);
      for (var observation : evidence.observations().entrySet()) {
        var question = observation.getKey().elements();
        if (!question.getFirst().equals(new JsonString("value"))) continue;
        var answer = ((JsonArray) observation.getValue()).elements();
        if (answer.size() < 2) continue;
        var binding = ((JsonArray) answer.get(1)).elements();
        String producer = ((JsonString) binding.getFirst()).value();
        String member = ((JsonString) binding.getLast()).value();
        if (SolveChanges.element(after, producer).solved().get(member)
            != EditorResult.SolveState.CURRENT) {
          throw new IllegalArgumentException(
              editName(before, after, edited)
                  + " puts "
                  + producer
                  + " out of date. This change is not supported yet.");
        }
      }
    }
  }

  /// Identify an added element by its full name, or a changed design by its path.
  private static String editName(
      EditorResult before, EditorResult after, List<DesignOffer.Retained> edits) {
    var existing =
        before.bound().orElseThrow().elements().stream().map(EditorResult.Element::name).toList();
    return after.bound().orElseThrow().elements().stream()
        .map(EditorResult.Element::name)
        .filter(name -> !existing.contains(name))
        .sorted(CodePointOrder.INSTANCE)
        .findFirst()
        .map(name -> "Adding " + name)
        .orElse("Editing " + edits.getFirst().path());
  }

  /// The graph uses full names. Only selection replay needs the solver's local view.
  static StaleOrder of(JobPaths paths, EditorResult result) throws IOException {
    var bound = result.bound().orElseThrow();
    var graph = StaleOrder.of(bound.elements(), result.metadata().orElseThrow());
    var layout = paths.layout();
    if (layout == null || !layout.features().contains(WorldFormat.PUBLISHED_VALUES)) return graph;
    var capture = bound.authoring().orElseThrow();
    var binding = WorkerBinding.localBinding(Engine.guardedBinding(result), layout.scope());
    var dependencies = new LinkedHashMap<String, Set<String>>();
    for (var element : bound.elements()) {
      var files = capture.files().getOrDefault(element.name(), Map.of());
      var targets = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (var member : element.solved().keySet()) {
        var path = files.get(member);
        if (path == null) continue;
        var file = capture.data().get(path);
        if (file == null) continue;
        var evidence = Engine.solvedValues(file.bytes());
        if (evidence.isEmpty()) continue;
        var record = evidence.orElseThrow();
        if (!record.element().equals(element.name()) || !record.member().equals(member)) continue;
        var queries =
            new ValueQueries(
                binding,
                layout.scope(),
                layout.scope().local(element.name()),
                record.solver(),
                (_, _) -> Optional.empty());
        targets.addAll(queries.dependencies(record));
      }
      dependencies.put(element.name(), targets);
    }
    return graph.withDependencies(dependencies);
  }
}
