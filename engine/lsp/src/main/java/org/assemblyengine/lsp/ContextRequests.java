package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.lsp.LspSession.Call;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// Answers the requests that read and change the session's stored file selection.
///
/// `ae/setContext` resolves each selector it is given before changing anything. A selector that
/// names no stored file, several, or one its reader refuses rejects the whole request, leaves the
/// context as it was, and reports each problem with the files that share the prefix. An accepted
/// selector is kept as the full digest it resolved to, so a stored file fetched later cannot make
/// it mean something else.
final class ContextRequests {
  /// LSP's `RequestFailed`: the parameters were valid, but the request could not be carried out.
  static final int REQUEST_FAILED = -32803;

  private ContextRequests() {}

  /// Answers `ae/context` and `ae/setContext`, or empty for any other method.
  static Optional<Reply> answer(Call call, EditorWorkspace workspace) throws EngineIoException {
    return switch (call.method()) {
      case "ae/context" ->
          Optional.of(
              call.params().isPresent()
                  ? EditorRequests.invalid()
                  : new Success(ContextJson.json(workspace.context())));
      case "ae/setContext" -> Optional.of(select(call, workspace));
      default -> Optional.empty();
    };
  }

  /// The status of the compile a view completed.
  static Reply status(Workspace.View view) {
    var ready = (Workspace.Ready) view.stage();
    return new Success(
        StatusProjection.status(
            ready.compile(),
            ready.result().context(),
            ready.result().versions(),
            ready.result().result()));
  }

  /// Resolves every selector, then applies the whole change or none of it.
  private static Reply select(Call call, EditorWorkspace workspace) throws EngineIoException {
    Optional<EditorContext.Request> request = call.params().flatMap(ContextJson::read);
    if (request.isEmpty() || request.orElseThrow().empty()) {
      return EditorRequests.invalid();
    }

    var problems = new ArrayList<JsonValue>();
    EditorContext.Change snapshot =
        resolve(request.orElseThrow().snapshot(), "snapshot", workspace, problems);
    EditorContext.Change registry =
        resolve(request.orElseThrow().registry(), "registry", workspace, problems);
    if (!problems.isEmpty()) {
      var data = new JsonObject(Map.of("problems", new JsonArray(List.copyOf(problems))));
      return new Failure(REQUEST_FAILED, "Context rejected", Optional.of(data));
    }

    EditorContext.Selection accepted =
        workspace.select(new EditorContext.Request(snapshot, registry));
    return new Success(ContextJson.json(accepted));
  }

  /// Replaces a selector by the full digest it names, or records why it cannot be used.
  private static EditorContext.Change resolve(
      EditorContext.Change change,
      String input,
      EditorWorkspace workspace,
      List<JsonValue> problems)
      throws EngineIoException {
    if (!(change instanceof EditorContext.Select(DigestPrefix selector))) {
      return change;
    }
    StoredResolution resolution =
        input.equals("snapshot")
            ? workspace
                .engine()
                .resolveSnapshot(
                    selector, path -> workspace.buffer(path).map(OpenBuffers.Buffer::text))
            : workspace.engine().resolveRegistry(selector);
    return switch (resolution) {
      case StoredResolution.Resolved resolved ->
          new EditorContext.Select(new DigestPrefix(resolved.digest()));
      case StoredResolution.Rejected rejected -> {
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("input", new JsonString(input));
        members.put("selector", new JsonString(selector.digits()));
        members.put("cause", new JsonString(rejected.cause().text()));
        members.put(
            "candidates",
            new JsonArray(rejected.candidates().stream().<JsonValue>map(JsonString::new).toList()));
        problems.add(new JsonObject(members));
        yield change;
      }
    };
  }
}
