package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.Workspace;

/// Answers `textDocument/codeAction` with the fixes of the current compile's diagnostics in the
/// requested range.
///
/// A fix is a workspace edit for the client to apply to its buffers. The server never applies,
/// saves or writes anything itself. A likely syntax edit requires the author's choice, even when
/// preferred. Clients can request confidence in the action data and its diagnostic.
final class CodeActions {
  private CodeActions() {}

  /// The quick fixes of the diagnostics that overlap the range in the document.
  static Reply answer(
      EditorWorkspace workspace, Workspace.View view, String path, QueryParameters.Ranged at) {
    var ready = (Workspace.Ready) view.stage();
    EditorResult result = ready.result().result();
    DiagnosticProjection projection = workspace.projection(ready);
    var spans = new EditorProjection(result.sources(), workspace::uri, workspace.encoding());
    var actions = new ArrayList<JsonValue>();

    for (int i = 0; i < result.findings().size(); i++) {
      EditorResult.Diagnostic finding = result.findings().get(i);
      Explanation explanation = ready.explanations().get(i);
      if (explanation.fixes().isEmpty()
          || !DiagnosticProjection.path(finding.finding().place()).equals(path)) {
        continue;
      }
      JsonObject diagnostic = projection.diagnostic(finding, explanation);
      if (!overlaps(diagnostic, at)) continue;
      for (Explanation.Fix fix : explanation.fixes()) {
        actions.add(action(workspace, spans, diagnostic, fix, projection.actionData(fix)));
      }
    }
    return new Success(new JsonArray(actions));
  }

  /// One quick fix as an LSP `CodeAction` with its workspace edit.
  private static JsonObject action(
      EditorWorkspace workspace,
      EditorProjection spans,
      JsonObject diagnostic,
      Explanation.Fix fix,
      JsonObject data) {
    var changes = new TreeMap<String, List<JsonValue>>(CodePointOrder.INSTANCE);
    for (Explanation.Edit edit : fix.edits()) {
      changes
          .computeIfAbsent(workspace.uri(edit.range().path()), _ -> new ArrayList<>())
          .add(
              new JsonObject(
                  Map.of(
                      "range", spans.range(edit.range()), "newText", new JsonString(edit.text()))));
    }
    var byUri = new LinkedHashMap<String, JsonValue>();
    changes.forEach((uri, edits) -> byUri.put(uri, new JsonArray(edits)));

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("title", new JsonString(fix.title()));
    members.put("kind", new JsonString("quickfix"));
    members.put("diagnostics", new JsonArray(List.of(diagnostic)));
    if (fix.preferred()) members.put("isPreferred", JsonBoolean.TRUE);
    members.put("edit", new JsonObject(Map.of("changes", new JsonObject(byUri))));
    members.put("data", data);
    return new JsonObject(members);
  }

  /// Whether a diagnostic's range meets the requested range, ends included.
  private static boolean overlaps(JsonObject diagnostic, QueryParameters.Ranged at) {
    Optional<Position> start = position(diagnostic, "start");
    Optional<Position> end = position(diagnostic, "end");
    if (start.isEmpty() || end.isEmpty()) return false;
    return compare(end.orElseThrow(), at.start()) >= 0
        && compare(start.orElseThrow(), at.end()) <= 0;
  }

  /// One end of a projected diagnostic's range.
  private static Optional<Position> position(JsonObject diagnostic, String end) {
    return diagnostic.members().get("range") instanceof JsonObject range
            && range.members().get(end) instanceof JsonObject position
            && position.members().get("line") instanceof JsonInteger line
            && position.members().get("character") instanceof JsonInteger character
        ? Optional.of(new Position((int) line.value(), (int) character.value()))
        : Optional.empty();
  }

  private static int compare(Position a, Position b) {
    return a.line() != b.line()
        ? Integer.compare(a.line(), b.line())
        : Integer.compare(a.character(), b.character());
  }
}
