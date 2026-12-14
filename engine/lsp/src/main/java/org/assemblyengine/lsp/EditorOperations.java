package org.assemblyengine.lsp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EditorQuery.Declaration;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.RetainedCompile;
import org.assemblyengine.engine.core.SceneReply;
import org.assemblyengine.lsp.LspSession.Call;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// Connects session requests and full-text notifications to one editor workspace.
final class EditorOperations implements LspSession.Operations, AutoCloseable {
  private final EditorContext.Selection startup;
  private final Workspace.Threads threads;
  private final CompileReports reports;
  private final Mode mode;
  private State state = new Uninitialized();

  /// The ordinary editor session or the compile process of a serve session.
  enum Mode {
    EDITOR,
    SERVE
  }

  /// The workspace is selected once initialization succeeds.
  private sealed interface State permits Uninitialized, Active {}

  /// No workspace has been selected.
  private record Uninitialized() implements State {}

  /// The selected workspace and the client's preferences.
  private record Active(EditorWorkspace workspace, Initialize.Client client) implements State {}

  /// The two full-text synchronization actions.
  private enum TextAction {
    OPEN,
    CHANGE
  }

  /// Actions that address a document without replacing its text.
  private enum DocumentAction {
    SAVE,
    CLOSE
  }

  EditorOperations(EditorContext.Selection startup, Workspace.Threads threads) {
    this(startup, threads, CompileReports.NONE);
  }

  /// Operations whose workspace tells `reports` of each compile it runs and binds.
  EditorOperations(
      EditorContext.Selection startup, Workspace.Threads threads, CompileReports reports) {
    this(startup, threads, reports, Mode.EDITOR);
  }

  /// Selects which session methods this workspace can answer.
  EditorOperations(
      EditorContext.Selection startup,
      Workspace.Threads threads,
      CompileReports reports,
      Mode mode) {
    this.startup = startup;
    this.threads = threads;
    this.reports = reports;
    this.mode = mode;
  }

  /// Starts from the command line's selection with the initialization options applied over it. Both
  /// together are the session's starting context, generation zero.
  @Override
  public void initialize(Initialize.Selection selection, LspSession.Output output) {
    Initialize.Client client = selection.client();
    EditorContext.Selection context =
        startup.with(client.context(), EditorContext.Origin.INITIALIZATION).atGeneration(0);
    var config =
        new EditorWorkspace.Config(
            selection.site(), context, selection.encoding(), output, threads, client.status());
    state = new Active(new EditorWorkspace(config, reports), client);
  }

  @Override
  public void restore(Restart restart) {
    workspace().restore(restart);
  }

  @Override
  public void initialized() {
    workspace().start();
  }

  @Override
  public void notification(Call call) throws IOException {
    if (call.params().isEmpty()) {
      return;
    }
    JsonValue params = call.params().orElseThrow();
    switch (call.method()) {
      case "textDocument/didOpen" -> readText(params, TextAction.OPEN);
      case "textDocument/didChange" -> readText(params, TextAction.CHANGE);
      case "textDocument/didSave" -> readDocument(params, DocumentAction.SAVE);
      case "textDocument/didClose" -> readDocument(params, DocumentAction.CLOSE);
      case "workspace/didChangeWatchedFiles" -> readWatched(params);
      default -> {}
    }
  }

  /// Classifies a fully validated batch before invalidating the current compile.
  private void readWatched(JsonValue params) throws IOException {
    var paths = WatchedParameters.read(params);
    if (paths.isPresent()) {
      workspace().watchedChange(paths.orElseThrow());
    }
  }

  /// Accepts a validated full-text replacement only for an eligible document.
  private void readText(JsonValue params, TextAction action) throws IOException {
    Optional<SyncParameters.Text> text =
        action == TextAction.OPEN ? SyncParameters.open(params) : SyncParameters.change(params);
    if (text.isEmpty()) {
      return;
    }
    SyncParameters.Text value = text.orElseThrow();
    Optional<String> path = path(value.uri());
    if (path.isPresent()) {
      var buffer = new OpenBuffers.Buffer(value.version(), value.text());
      if (action == TextAction.OPEN) {
        workspace().open(path.orElseThrow(), buffer);
      } else {
        workspace().change(path.orElseThrow(), buffer);
      }
    }
  }

  /// Saves or closes an eligible document without changing its buffer text.
  private void readDocument(JsonValue params, DocumentAction action) throws IOException {
    Optional<String> uri =
        action == DocumentAction.SAVE ? SyncParameters.save(params) : SyncParameters.uri(params);
    if (uri.isEmpty()) {
      return;
    }
    Optional<String> path = path(uri.orElseThrow());
    if (path.isPresent()) {
      if (action == DocumentAction.SAVE) {
        workspace().save(path.orElseThrow());
      } else {
        workspace().close(path.orElseThrow());
      }
    }
  }

  @Override
  public Optional<CompletableFuture<Reply>> request(Call call) throws IOException {
    if (mode == Mode.SERVE
        && (call.method().equals("ae/scene/designCells")
            || call.method().equals("ae/scene/tiles"))) {
      return Optional.of(scene(call));
    }
    Optional<Reply> context = ContextRequests.answer(call, workspace());
    if (context.isPresent()) {
      return Optional.of(CompletableFuture.completedFuture(context.orElseThrow()));
    }
    if (call.method().equals("ae/status")) {
      if (call.params().isPresent()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(compiled(ContextRequests::status));
    }
    if (call.method().equals("textDocument/codeAction")) {
      Optional<QueryParameters.Ranged> ranged = call.params().flatMap(QueryParameters::codeAction);
      Optional<String> path =
          ranged.isEmpty() ? Optional.empty() : path(ranged.orElseThrow().uri());
      if (path.isEmpty()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(
          compiled(view ->
              CodeActions.answer(workspace(), view, path.orElseThrow(), ranged.orElseThrow())));
    }
    if (call.method().equals("ae/elements")) {
      if (call.params().isPresent()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(compiled(view -> SnapshotRequests.elements(view, workspace().encoding())));
    }
    if (call.method().equals("ae/elementCells")) {
      Optional<QueryParameters.ElementCells> query =
          call.params().flatMap(QueryParameters::elementCells);
      if (query.isEmpty()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(
          compiled(
              view -> SnapshotRequests.cells(view, workspace().encoding(), query.orElseThrow())));
    }
    if (call.method().equals("ae/workspace/members")) {
      var query = call.params().flatMap(QueryParameters::members);
      if (query.isEmpty()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(
          compiled(
              view -> SnapshotRequests.members(view, workspace().encoding(), query.orElseThrow())));
    }
    if (call.method().equals("ae/workspace/settings")) {
      var query =
          call.params().isEmpty()
              ? Optional.of(new QueryParameters.Settings(Optional.empty(), false))
              : call.params().flatMap(QueryParameters::settings);
      if (query.isEmpty()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(
          compiled(view ->
              SnapshotRequests.settings(view, workspace().encoding(), query.orElseThrow())));
    }
    if (call.method().equals("ae/workspace/print")) {
      var query = call.params().flatMap(QueryParameters::print);
      if (query.isEmpty()) {
        return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
      }
      return Optional.of(
          compiled(view -> SnapshotRequests.print(workspace(), view, query.orElseThrow())));
    }
    if (!standard(call.method())) {
      return Optional.empty();
    }
    Optional<EditorRequests.Query> query = query(call);
    if (query.isEmpty()) {
      return Optional.of(CompletableFuture.completedFuture(EditorRequests.invalid()));
    }
    Function<EditorResult, Reply> answer =
        result ->
            EditorRequests.answer(
                call.method(),
                query.orElseThrow(),
                workspace(),
                result,
                ((Active) state).client().hover());
    if (!tolerant(call.method())) {
      return Optional.of(
          compiled(view -> answer.apply(((Workspace.Ready) view.stage()).result().result())));
    }
    return Optional.of(
        workspace()
            .currentView()
            .thenApply(view ->
                answer.apply(
                    view.stage() instanceof Workspace.Blocked blocked
                        ? blocked.parsed()
                        : ((Workspace.Ready) view.stage()).result().result())));
  }

  /// Captures the ordered view before a scene request leaves the session reader.
  private CompletableFuture<Reply> scene(Call call) {
    var captured = workspace().currentView();
    var params = call.params().orElse(JsonNull.NULL);
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            var retained =
                (java.util.function.Supplier<RetainedCompile>) () -> retained(captured.join());
            SceneReply reply =
                call.method().equals("ae/scene/tiles")
                    ? workspace().engine().sceneTiles(params, retained)
                    : workspace().engine().designCells(params, retained);
            return sceneReply(reply);
          } catch (IOException failure) {
            throw new CompletionException(failure);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CompletionException(interrupted);
          }
        },
        threads.workers());
  }

  @Override
  public boolean acceptsSceneRequests() {
    return mode == Mode.SERVE;
  }

  /// Projects the captured checkpoint and the freshness of its view.
  private static RetainedCompile retained(Workspace.View view) {
    if (view.bound().isEmpty()) return RetainedCompile.NONE;
    BoundSnapshot bound = view.bound().orElseThrow();
    boolean stale = SnapshotRequests.freshness(view) == SnapshotProjection.Freshness.STALE;
    return switch (bound.availability()) {
      case BoundSnapshot.Unknown _ ->
          new RetainedCompile.Unknown(bound.id(), stale, bound.versions());
      case BoundSnapshot.Unlowered _ ->
          new RetainedCompile.Bound(bound.id(), stale, bound.versions(), Optional.empty());
      case BoundSnapshot.Ready ready ->
          new RetainedCompile.Bound(
              bound.id(), stale, bound.versions(), Optional.of(ready.recipe().design()));
    };
  }

  /// Preserves the engine's result and structured refusal data.
  private static Reply sceneReply(SceneReply reply) {
    return switch (reply) {
      case SceneReply.Result result -> new LspSession.Success(result.value());
      case SceneReply.Refused refused -> {
        var error = (JsonObject) refused.error();
        yield new LspSession.Failure(
            refused.code(), refused.message(), Optional.ofNullable(error.members().get("data")));
      }
    };
  }

  /// Answers a request from a compile of the current inputs, or refuses it with `Compile stopped`
  /// and the reason `time_limit` while the inputs are of the identity whose compile ran past its
  /// limit, so no compile of them may run.
  private CompletableFuture<Reply> compiled(Function<Workspace.View, Reply> answer) {
    return workspace()
        .currentView()
        .thenApply(
            view -> view.stage() instanceof Workspace.Blocked ? stopped() : answer.apply(view));
  }

  /// The refusal of a request that needs a compile while no compile of the inputs may run.
  private static Reply stopped() {
    var data = new JsonObject(Map.of("reason", new JsonString("time_limit")));
    return new LspSession.Failure(-32803, "Compile stopped", Optional.of(data));
  }

  /// Whether a standard method is answered from a tolerant parse, which needs no compile: the
  /// others answer from what a compile found.
  private static boolean tolerant(String method) {
    return switch (method) {
      case "textDocument/completion", "textDocument/hover", "textDocument/formatting" -> true;
      default -> false;
    };
  }

  /// Parses a standard method's required parameters and resolves its document identity.
  private Optional<EditorRequests.Query> query(Call call) throws IOException {
    if (call.params().isEmpty()) {
      return Optional.empty();
    }
    JsonValue params = call.params().orElseThrow();
    if (call.method().equals("textDocument/references")) {
      Optional<QueryParameters.References> refs = QueryParameters.references(params);
      if (refs.isEmpty()) return Optional.empty();
      var value = refs.orElseThrow();
      return located(value.located(), value.declaration());
    }
    if (call.method().equals("textDocument/documentSymbol")
        || call.method().equals("textDocument/formatting")) {
      Optional<String> uri =
          call.method().equals("textDocument/formatting")
              ? QueryParameters.formatting(params)
              : SyncParameters.uri(params);
      if (uri.isEmpty()) return Optional.empty();
      return path(uri.orElseThrow())
          .map(value -> new EditorRequests.Query(value, Optional.empty(), Declaration.OMIT));
    }
    Optional<QueryParameters.Located> located = QueryParameters.located(params);
    return located.isEmpty() ? Optional.empty() : located(located.orElseThrow(), Declaration.OMIT);
  }

  /// Resolves the path in a position-bearing request.
  private Optional<EditorRequests.Query> located(
      QueryParameters.Located located, Declaration declaration) throws IOException {
    return path(located.uri())
        .map(
            value -> new EditorRequests.Query(value, Optional.of(located.position()), declaration));
  }

  /// Uses the Engine's discovery rules without normalizing filesystem traversal.
  private Optional<String> path(String uri) throws IOException {
    Optional<Path> path = Initialize.filePath(uri);
    return path.isEmpty()
        ? Optional.empty()
        : workspace().engine().editorDocumentPath(path.orElseThrow());
  }

  /// Recognizes exactly the six advertised standard methods.
  private static boolean standard(String method) {
    return switch (method) {
      case "textDocument/completion",
          "textDocument/hover",
          "textDocument/definition",
          "textDocument/references",
          "textDocument/documentSymbol",
          "textDocument/formatting" ->
          true;
      default -> false;
    };
  }

  @Override
  public void resynchronize() {
    if (state instanceof Active active) active.workspace().resynchronize();
  }

  @Override
  public boolean resynchronizing() {
    return state instanceof Active active && active.workspace().resynchronizing();
  }

  @Override
  public void close() {
    if (state instanceof Active active) active.workspace().close();
  }

  /// Returns the workspace selected by initialization.
  private EditorWorkspace workspace() {
    return ((Active) state).workspace();
  }
}
