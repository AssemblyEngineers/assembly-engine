package org.assemblyengine.lsp;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorQuery.Declaration;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.OpenBuffers;

/// Projects standard editor requests against one captured compile.
final class EditorRequests {
  private EditorRequests() {}

  /// A validated document path and optional position, reference context or new name.
  record Query(
      String path, Optional<Position> position, Declaration declaration, Optional<String> newName) {
    /// A query that asks for no new name.
    Query(String path, Optional<Position> position, Declaration declaration) {
      this(path, position, declaration, Optional.empty());
    }
  }

  /// Runs a validated request on the exact source and metadata captured by the compile, writing a
  /// hover in the markup the client prefers. A locked library's file has no formatting edit whether
  /// or not the compile could read it.
  static Reply answer(
      String method,
      Query query,
      EditorWorkspace workspace,
      EditorResult result,
      Initialize.Markup markup) {
    if (method.equals("textDocument/formatting") && Engine.isLibraryFile(query.path())) {
      return noEdit();
    }
    Optional<Source> placed = result.placed(query.path());
    if (placed.isEmpty()) {
      return invalid();
    }
    Source source = placed.orElseThrow();
    var held = new LinkedHashMap<>(result.sources());
    held.putAll(result.kits());
    var projection = new EditorProjection(held, workspace::uri, workspace.encoding());
    Engine engine = workspace.engine();
    if (method.equals("textDocument/documentSymbol")) {
      return new Success(projection.symbols(engine.editorSymbols(result, query.path())));
    }
    if (method.equals("textDocument/formatting")) {
      JsonValue edits =
          engine
              .editorFormat(result, query.path())
              .<JsonValue>map(text -> projection.format(query.path(), text))
              .orElseGet(() -> new JsonArray(List.of()));
      return new Success(edits);
    }

    String text = new String(source.bytes(), StandardCharsets.UTF_8);
    var positions = new SourcePositions(text, workspace.encoding());
    OptionalInt offset = positions.offsetAt(query.position().orElseThrow());
    if (offset.isEmpty()) {
      return invalid();
    }
    int codePoints = text.codePointCount(0, offset.orElseThrow());
    return switch (method) {
      case "textDocument/completion" ->
          new Success(
              projection.completion(engine.editorCompletion(result, query.path(), codePoints)));
      case "textDocument/hover" ->
          new Success(
              engine
                  .editorHover(result, query.path(), codePoints)
                  .<JsonValue>map(hover -> projection.hover(hover, markup))
                  .orElse(JsonNull.NULL));
      case "textDocument/definition" ->
          new Success(
              projection.locations(engine.editorDefinition(result, query.path(), codePoints)));
      case "textDocument/references" ->
          new Success(
              projection.locations(
                  engine.editorReferences(result, query.path(), codePoints, query.declaration())));
      case "textDocument/prepareRename" ->
          new Success(
              engine
                  .editorPrepareRename(result, query.path(), codePoints)
                  .<JsonValue>map(projection::range)
                  .orElse(JsonNull.NULL));
      case "textDocument/rename" ->
          rename(engine, result, query, codePoints, query.newName().orElseThrow(), projection);
      default -> throw new IllegalArgumentException("unrecognized editor method: " + method);
    };
  }

  /// A refused rename is an error with the reason as its message.
  private static Reply rename(
      Engine engine,
      EditorResult result,
      Query query,
      int codePoints,
      String newName,
      EditorProjection projection) {
    return switch (engine.editorRename(result, query.path(), codePoints, newName)) {
      case EditorQuery.Rename.Changes changes ->
          new Success(projection.rename(changes.words(), newName));
      case EditorQuery.Rename.Refused refused -> new Failure(-32803, refused.reason());
    };
  }

  /// Formats the open text of a kit. This takes it from the buffer, which needs no compile, and a
  /// kit that is not open has none to format. A locked library's kit has no edit, open or not.
  static Reply formatKit(String path, EditorWorkspace workspace) {
    if (Engine.isLibraryFile(path)) {
      return noEdit();
    }
    Optional<OpenBuffers.Buffer> buffer = workspace.buffer(path);
    if (buffer.isEmpty()) {
      return invalid();
    }
    byte[] bytes = buffer.orElseThrow().text().getBytes(StandardCharsets.UTF_8);
    var projection =
        new EditorProjection(Map.of(path, new Source(bytes)), workspace::uri, workspace.encoding());
    JsonValue edits =
        Engine.canonicalText(path, bytes)
            .<JsonValue>map(text -> projection.format(path, text))
            .orElseGet(() -> new JsonArray(List.of()));
    return new Success(edits);
  }

  /// The answer to formatting a document the server changes nothing in.
  private static Success noEdit() {
    return new Success(new JsonArray(List.of()));
  }

  /// Produces the shared error for a document or position that cannot be queried.
  static Failure invalid() {
    return new Failure(-32602, "Invalid params");
  }
}
