package org.assemblyengine.lsp;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.lsp.LspSession.Call;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;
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
    WORLD_EDITOR,
    SERVE,
    WORLD
  }

  /// The workspace is selected once initialization succeeds.
  private sealed interface State permits Uninitialized, Active {}

  /// No workspace has been selected.
  private record Uninitialized() implements State {}

  /// The selected workspace and the client's hover markup for its replies.
  private record Active(EditorWorkspace workspace, Initialize.Markup hover) implements State {}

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

  /// Ordinary editor initialization may omit the Studio identity. An explicit identity must match.
  @Override
  public boolean accepts(Initialize.Selection selection, JsonValue params) throws IOException {
    if (mode != Mode.WORLD_EDITOR) return true;
    var layout = WorldLayout.open(selection.site());
    if (!(params instanceof JsonObject root)
        || !(root.members().get("initializationOptions") instanceof JsonObject options)
        || !(options.members().get("ae") instanceof JsonObject ae))
      return layout.features().isEmpty();
    var fields = ae.members();
    if (!layout.features().isEmpty() || fields.containsKey("features")) {
      var features =
          new JsonArray(layout.features().stream().<JsonValue>map(JsonString::new).toList());
      if (!features.equals(fields.get("features"))) return false;
    }
    if (!fields.containsKey("worldFormat")
        && !fields.containsKey("world")
        && !fields.containsKey("assembly")) return layout.features().isEmpty();
    return new JsonInteger(2).equals(fields.get("worldFormat"))
        && new JsonString(layout.world()).equals(fields.get("world"))
        && new JsonString(layout.assembly()).equals(fields.get("assembly"));
  }

  /// Starts from the command line's selection with the initialization options applied over it. Both
  /// together are the session's starting context, generation zero.
  @Override
  public void initialize(Initialize.Selection selection, LspSession.Output output)
      throws IOException {
    Initialize.Client client = selection.client();
    EditorContext.Selection context =
        startup.with(client.context(), EditorContext.Origin.INITIALIZATION).atGeneration(0);
    var config =
        new EditorWorkspace.Config(
            selection.site(),
            context,
            selection.encoding(),
            output,
            threads,
            client.status(),
            client.fixConfidence());
    var engine =
        mode == Mode.WORLD || mode == Mode.WORLD_EDITOR
            ? new Engine(WorldLayout.open(selection.site()))
            : new Engine(selection.site());
    state = new Active(new EditorWorkspace(config, reports, engine), client.hover());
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
    EditorWorkspace workspace = workspace();
    Optional<String> path =
        action == TextAction.OPEN
            ? synchronizedPath(workspace, value.uri())
            : openPath(workspace, value.uri());
    if (path.isPresent()) {
      var buffer = new OpenBuffers.Buffer(value.version(), value.text());
      if (action == TextAction.OPEN) {
        workspace.open(path.orElseThrow(), buffer);
      } else {
        workspace.change(path.orElseThrow(), buffer);
      }
    }
  }

  /// Saves or closes an open document without changing its buffer text.
  private void readDocument(JsonValue params, DocumentAction action) {
    Optional<String> uri =
        action == DocumentAction.SAVE ? SyncParameters.save(params) : SyncParameters.uri(params);
    if (uri.isEmpty()) {
      return;
    }
    EditorWorkspace workspace = workspace();
    Optional<String> path = openPath(workspace, uri.orElseThrow());
    if (path.isPresent()) {
      if (action == DocumentAction.SAVE) {
        workspace.save(path.orElseThrow());
      } else {
        workspace.close(path.orElseThrow());
      }
    }
  }

  @Override
  public Optional<CompletableFuture<Reply>> request(Call call) throws IOException {
    Active active = (Active) state;
    EditorWorkspace workspace = active.workspace();
    if (mode == Mode.WORLD && call.method().equals(ComponentRequests.METHOD)) {
      return Optional.of(
          ComponentRequests.start(
              call.params().orElse(JsonNull.NULL), threads.workers(), workspace.engine()));
    }
    if (served() && call.method().equals(RollbackComparisonRequests.METHOD)) {
      return Optional.of(
          RollbackComparisonRequests.start(
              call.params().orElse(JsonNull.NULL),
              threads.workers(),
              workspace.engine()::compareRollback));
    }
    if (acceptsSceneRequests()
        && (call.method().equals("ae/scene/designCells")
            || call.method().equals("ae/scene/tiles"))) {
      return Optional.of(scene(call, workspace));
    }
    Optional<Reply> context = ContextRequests.answer(call, workspace);
    if (context.isPresent()) {
      return context.map(CompletableFuture::completedFuture);
    }
    return workspaceRequest(call, active);
  }

  /// Routes requests after any preceding context change has been accepted on the session reader.
  private static Optional<CompletableFuture<Reply>> workspaceRequest(Call call, Active active)
      throws IOException {
    EditorWorkspace workspace = active.workspace();
    var encoding = workspace.encoding();
    return switch (call.method()) {
      case "ae/status" -> Optional.of(parameterless(workspace, call, ContextRequests::status));
      case "ae/elements" ->
          Optional.of(
              parameterless(workspace, call, view -> SnapshotRequests.elements(view, encoding)));
      case "ae/elementCells" ->
          Optional.of(
              compiledQuery(
                  workspace,
                  call,
                  QueryParameters::elementCells,
                  (view, query) -> SnapshotRequests.cells(view, encoding, query)));
      case "ae/workspace/members" ->
          Optional.of(
              compiledQuery(
                  workspace,
                  call,
                  QueryParameters::members,
                  (view, query) -> SnapshotRequests.members(view, encoding, query)));
      case "ae/workspace/settings" -> Optional.of(settings(workspace, call));
      case "ae/workspace/print" ->
          Optional.of(
              compiledQuery(
                  workspace,
                  call,
                  QueryParameters::print,
                  (view, query) -> SnapshotRequests.print(workspace, view, query)));
      case "textDocument/codeAction" -> Optional.of(codeAction(workspace, call));
      case "ae/workspace/kit" ->
          Optional.of(CompletableFuture.completedFuture(KitRequests.read(call, workspace)));
      case "ae/workspace/kitHeights" ->
          Optional.of(CompletableFuture.completedFuture(KitRequests.heights(call, workspace)));
      case "ae/workspace/paint" ->
          Optional.of(CompletableFuture.completedFuture(KitRequests.paint(call, workspace)));
      case "ae/workspace/section" ->
          Optional.of(CompletableFuture.completedFuture(KitRequests.section(call, workspace)));
      default -> documentRequest(call, active);
    };
  }

  /// Only omitted settings parameters select the default without parsing a JSON object.
  private static CompletableFuture<Reply> settings(EditorWorkspace workspace, Call call) {
    var query =
        call.params().isEmpty()
            ? Optional.of(new QueryParameters.Settings(Optional.empty(), false, false))
            : call.params().flatMap(QueryParameters::settings);
    return query
        .map(accepted ->
            compiled(
                workspace, view -> SnapshotRequests.settings(view, workspace.encoding(), accepted)))
        .orElseGet(EditorOperations::invalid);
  }

  /// Resolves the document before waiting for its compiled findings.
  private static CompletableFuture<Reply> codeAction(EditorWorkspace workspace, Call call)
      throws IOException {
    var range = call.params().flatMap(QueryParameters::codeAction);
    if (range.isEmpty()) {
      return invalid();
    }
    QueryParameters.Ranged target = range.orElseThrow();
    Optional<String> kit = kitPath(workspace, target.uri());
    if (kit.filter(held -> workspace.buffer(held).isPresent()).isPresent()) {
      // No finding of a kit has a fix that needs no decision.
      return CompletableFuture.completedFuture(new Success(new JsonArray(List.of())));
    }
    var path = documentPath(workspace, target.uri());
    if (path.isEmpty()) {
      return invalid();
    }
    String document = path.orElseThrow();
    return compiled(workspace, view -> CodeActions.answer(workspace, view, document, target));
  }

  /// Distinguishes unknown methods from invalid targets before capturing a workspace view.
  private static Optional<CompletableFuture<Reply>> documentRequest(Call call, Active active)
      throws IOException {
    var recognized = DocumentQueryMethod.named(call.method());
    if (recognized.isEmpty()) {
      return Optional.empty();
    }
    DocumentQueryMethod method = recognized.orElseThrow();
    var target = call.params().flatMap(method::read);
    if (target.isEmpty()) {
      return Optional.of(invalid());
    }
    var document = target.orElseThrow();
    Optional<String> kit = kitPath(active.workspace(), document.uri());
    if (method == DocumentQueryMethod.FORMATTING && kit.isPresent()) {
      Reply reply = EditorRequests.formatKit(kit.orElseThrow(), active.workspace());
      return Optional.of(CompletableFuture.completedFuture(reply));
    }
    // Every other query answers from a compile, which holds a kit only while its text is open.
    var path =
        kit.isPresent()
            ? kit.filter(held -> active.workspace().buffer(held).isPresent())
            : documentPath(active.workspace(), document.uri());
    if (path.isEmpty()) {
      return Optional.of(invalid());
    }
    EditorRequests.Query query = document.atPath(path.orElseThrow());
    return Optional.of(
        active
            .workspace()
            .currentView()
            .thenApply(view -> answerDocument(active, method, query, view)));
  }

  /// A stopped compile can only supply the tolerant parse of the same inputs.
  private static Reply answerDocument(
      Active active, DocumentQueryMethod method, EditorRequests.Query query, Workspace.View view) {
    EditorResult result;
    if (view.stage() instanceof Workspace.Blocked blocked) {
      if (!method.toleratesBlockedCompile()) {
        return stopped();
      }
      result = blocked.parsed();
    } else {
      result = ((Workspace.Ready) view.stage()).result().result();
    }
    return EditorRequests.answer(
        method.wireName(), query, active.workspace(), result, active.hover());
  }

  /// Hands the reader a saved-input operation that neither captures a view nor joins a compile.
  @Override
  public Optional<ColumnProbeRequests.Read> columnProbe() {
    if (!acceptsSceneRequests()) return Optional.empty();
    var engine = workspace().engine();
    return Optional.of(params -> sceneReply(engine.probeColumns(params)));
  }

  /// Scene tiles and design cells retain the editor view taken on the reader.
  private CompletableFuture<Reply> scene(Call call, EditorWorkspace workspace) {
    var params = call.params().orElse(JsonNull.NULL);
    Supplier<RetainedCompile> retained = captureCompile(workspace);
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            SceneReply reply =
                call.method().equals("ae/scene/tiles")
                    ? workspace.engine().sceneTiles(params, retained)
                    : workspace.engine().designCells(params, retained);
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

  /// Captures the view before the request leaves the reader, then waits only if Engine needs it.
  private static Supplier<RetainedCompile> captureCompile(EditorWorkspace workspace) {
    var captured = workspace.currentView();
    return () -> retained(captured.join());
  }

  @Override
  public boolean acceptsSceneRequests() {
    return served();
  }

  /// The direct editor never receives the Studio front's job or scene permissions.
  private boolean served() {
    return mode == Mode.SERVE || mode == Mode.WORLD;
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

  /// A supplied parameter value, including JSON null, is an error for a parameterless request.
  private static CompletableFuture<Reply> parameterless(
      EditorWorkspace workspace, Call call, Function<Workspace.View, Reply> answer) {
    return call.params().isEmpty() ? compiled(workspace, answer) : invalid();
  }

  /// Parameter refusals are independent of whether the current compile can finish.
  private static <Q> CompletableFuture<Reply> compiledQuery(
      EditorWorkspace workspace,
      Call call,
      Function<JsonValue, Optional<Q>> read,
      BiFunction<Workspace.View, Q, Reply> answer) {
    return call.params()
        .flatMap(read)
        .map(query -> compiled(workspace, view -> answer.apply(view, query)))
        .orElseGet(EditorOperations::invalid);
  }

  /// Captures one view on the reader so the response uses the same compile and retained binding.
  private static CompletableFuture<Reply> compiled(
      EditorWorkspace workspace, Function<Workspace.View, Reply> answer) {
    return workspace
        .currentView()
        .thenApply(
            view -> view.stage() instanceof Workspace.Blocked ? stopped() : answer.apply(view));
  }

  private static CompletableFuture<Reply> invalid() {
    return CompletableFuture.completedFuture(EditorRequests.invalid());
  }

  /// The refusal of a request that needs a compile while no compile of the inputs may run.
  private static Reply stopped() {
    var data = new JsonObject(Map.of("reason", new JsonString("time_limit")));
    return new LspSession.Failure(-32803, "Compile stopped", Optional.of(data));
  }

  /// Uses the Engine's discovery rules without normalizing filesystem traversal.
  private static Optional<String> documentPath(EditorWorkspace workspace, String uri)
      throws IOException {
    Optional<Path> path = Initialize.filePath(uri);
    return path.isEmpty()
        ? Optional.empty()
        : workspace.engine().editorDocumentPath(path.orElseThrow());
  }

  /// The identity of a document that is a kit of the site or of a locked library.
  private static Optional<String> kitPath(EditorWorkspace workspace, String uri)
      throws IOException {
    Optional<Path> path = Initialize.filePath(uri);
    return path.isEmpty() ? Optional.empty() : workspace.engine().editorKitPath(path.orElseThrow());
  }

  /// The identity of a document whose text the client may open for synchronization: a design or a
  /// kit.
  private static Optional<String> synchronizedPath(EditorWorkspace workspace, String uri)
      throws IOException {
    Optional<String> design = documentPath(workspace, uri);
    return design.isPresent() ? design : kitPath(workspace, uri);
  }

  /// The identity of the open document a URI names, or empty. The rules that admitted it are not
  /// asked again, since the lock or the directories may have changed since, and a document stays
  /// the client's to change and close until it does close it. The identity is the path below the
  /// site with its `.` and `..` segments resolved, as it was when the document was opened.
  private static Optional<String> openPath(EditorWorkspace workspace, String uri) {
    Path site = workspace.site().toAbsolutePath().normalize();
    return Initialize.filePath(uri)
        .map(Path::normalize)
        .filter(path -> path.startsWith(site))
        .map(path -> site.relativize(path).toString().replace(File.separatorChar, '/'))
        .filter(path -> workspace.buffer(path).isPresent());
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
