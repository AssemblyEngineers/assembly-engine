package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.jspecify.annotations.Nullable;

/// An operation's evidence stays with the command, including when a job replaces a capture.
final class TerminalFindings {
  private final TerminalText text = new TerminalText();
  private EditorResult result = FindingContext.sources(Map.of());
  private @Nullable FindingContext context;
  private StopPlaces.@Nullable Captured stops;

  void capture(EditorResult result) {
    this.result = result;
    context = null;
    stops = null;
  }

  void stops(JsonObject reply, JsonObject result) {
    stops = StopPlaces.read(reply, result).orElse(null);
  }

  /// Delay recovering the editor's syntax until a finding actually needs it.
  private FindingContext context() {
    if (context == null) context = new FindingContext(result);
    return context;
  }

  /// The explanation and the operation's standing and source line, shared by the three forms.
  record Explained(
      FindingContext context, Explanation explanation, String standing, Optional<String> source) {}

  /// The stopped job's line comes from the worker, even when its starting binding changed.
  private Explained explain(Finding finding, int index) {
    var captured = context();
    var explanation = captured.explain(finding, index);
    var evidence = stops;
    if (finding.cause() == Cause.STOPPED && evidence != null) {
      captured = evidence.context();
      explanation = explanation.withStops(evidence.places());
    }
    Optional<String> line =
        explanation.primary().isPresent()
            ? line(captured, explanation.primary().orElseThrow())
            : finding.place() instanceof Place.Position point
                ? captured.line(point.path(), point.line())
                : Optional.empty();
    return new Explained(captured, explanation, captured.standing(finding).text(), line);
  }

  private static Optional<String> line(FindingContext context, Explanation.Related primary) {
    var range = primary.range();
    return context.line(range.path(), context.position(range.path(), range.start()).line());
  }

  String text(Finding finding, Rendering rendering) {
    return text(finding, rendering, 0);
  }

  String text(Finding finding, Rendering rendering, int index) {
    return text.render(explain(finding, index), rendering);
  }

  /// Keep the original event and finding members, including solve choices, exactly as encoded.
  JsonValue addTo(Event event, JsonValue encoded) {
    List<Finding> findings = findings(event);
    if (findings.isEmpty()) return encoded;
    var members = new LinkedHashMap<>(((JsonObject) encoded).members());
    // `ae validate` answers with its findings, so they stand inside the result of its last event.
    if (event instanceof Event.Validated) {
      members.put("result", explained(findings, Objects.requireNonNull(members.get("result"))));
      return new JsonObject(members);
    }
    return explained(findings, encoded);
  }

  /// Adds its explanation to each element of the member `findings`, which lists the same findings
  /// in the same order.
  private JsonObject explained(List<Finding> findings, JsonValue holder) {
    var members = new LinkedHashMap<>(((JsonObject) holder).members());
    var originals = ((JsonArray) Objects.requireNonNull(members.get("findings"))).elements();
    var updated = new ArrayList<JsonValue>();
    for (int index = 0; index < findings.size(); index++) {
      var fields = new LinkedHashMap<>(((JsonObject) originals.get(index)).members());
      fields.put("explanation", TerminalJson.of(explain(findings.get(index), index)));
      updated.add(new JsonObject(fields));
    }
    members.put("findings", new JsonArray(updated));
    return new JsonObject(members);
  }

  /// The finding lists of these commands, in the same order as the event encoder writes them.
  private static List<Finding> findings(Event event) {
    if (event instanceof Event.Planned planned) return planned.findings();
    if (event instanceof Event.Refused refused) return refused.findings();
    if (event instanceof Event.WaitingForSolve waiting) return waiting.findings();
    if (event instanceof Event.SolveRefused refused) return refused.findings();
    if (event instanceof Event.StaleSolveRefused refused) return refused.findings();
    if (event instanceof Event.Warned warned) return warned.findings();
    if (event instanceof Event.Validated validated) return validated.validation().plainFindings();
    return List.of();
  }
}
