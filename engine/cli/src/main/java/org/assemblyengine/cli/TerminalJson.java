package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.Explanation;

/// Encode the editor's evidence against the operation's original bytes.
final class TerminalJson {
  private TerminalJson() {}

  static JsonObject of(TerminalFindings.Explained finding) {
    return of(finding, FixConfidence.OMIT);
  }

  /// Keep each optional member present, including a null source or root.
  static JsonObject of(TerminalFindings.Explained finding, FixConfidence fixConfidence) {
    var explanation = finding.explanation();
    var context = finding.context();
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("standing", new JsonString(finding.standing()));
    members.put("category", new JsonString(explanation.category().name().toLowerCase(Locale.ROOT)));
    members.put("summary", new JsonString(explanation.summary()));
    members.put("source", finding.source().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL));
    members.put(
        "facts",
        new JsonArray(
            explanation.facts().stream()
                .<JsonValue>map(fact ->
                    new JsonObject(
                        Map.of(
                            "name",
                            new JsonString(fact.name()),
                            "value",
                            new JsonString(fact.value()))))
                .toList()));
    members.put("details", strings(explanation.details()));
    members.put(
        "steps",
        new JsonArray(
            explanation.steps().stream()
                .<JsonValue>map(step ->
                    new JsonObject(
                        Map.of(
                            "text",
                            new JsonString(step.text()),
                            "example",
                            step.example().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL))))
                .toList()));
    members.put(
        "primary",
        explanation
            .primary()
            .<JsonValue>map(place -> range(context, place.range(), "message", place.message()))
            .orElse(JsonNull.NULL));
    members.put(
        "related",
        new JsonArray(
            explanation.related().stream()
                .<JsonValue>map(place -> range(context, place.range(), "message", place.message()))
                .toList()));
    members.put(
        "fixes",
        new JsonArray(
            explanation.fixes().stream()
                .<JsonValue>map(fix -> fix(context, fix, fixConfidence))
                .toList()));
    members.put("root", explanation.root().map(EventJson::finding).orElse(JsonNull.NULL));
    members.put("references", strings(explanation.references()));
    return new JsonObject(members);
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }

  /// Every edit in one fix addresses the same original files.
  private static JsonObject fix(
      FindingContext context, Explanation.Fix fix, FixConfidence fixConfidence) {
    var edits =
        fix.edits().stream()
            .<JsonValue>map(edit -> range(context, edit.range(), "text", edit.text()))
            .toList();
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("title", new JsonString(fix.title()));
    fields.put("effect", new JsonString(fix.effect()));
    fields.put("preferred", fix.preferred() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    fields.put("edits", new JsonArray(edits));
    if (fixConfidence == FixConfidence.INCLUDE) {
      fix.sure().ifPresent(sure -> fields.put("sure", new JsonString(sure)));
    }
    return new JsonObject(fields);
  }

  /// Related places and edits both use an inclusive start and exclusive end.
  private static JsonObject range(
      FindingContext context, EditorQuery.Range range, String key, String text) {
    return new JsonObject(
        Map.of(
            "path",
            new JsonString(range.path()),
            "start",
            position(context.position(range.path(), range.start())),
            "end",
            position(context.position(range.path(), range.end())),
            key,
            new JsonString(text)));
  }

  static JsonArray position(FindingContext.Position position) {
    return new JsonArray(
        List.of(new JsonInteger(position.line()), new JsonInteger(position.column())));
  }
}
