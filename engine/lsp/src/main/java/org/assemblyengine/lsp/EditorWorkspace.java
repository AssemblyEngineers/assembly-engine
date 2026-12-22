package org.assemblyengine.lsp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CompileScheduler.CompileResult;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// One editor session's workspace as the language server sees it: the protocol-free core, and the
/// diagnostics and status notifications it publishes for each compile.
final class EditorWorkspace implements AutoCloseable {
  /// Whether the client asked for an `ae/status` notification after each published compile.
  enum StatusNotifications {
    SEND,
    OMIT
  }

  /// The selected site, starting stored inputs, protocol encoding and output boundary.
  record Config(
      Path site,
      EditorContext.Selection context,
      Encoding encoding,
      LspSession.Output output,
      Workspace.Threads threads,
      StatusNotifications status) {}

  private final Config config;
  private final CompileReports reports;
  private final Workspace core;
  // The paths whose last notification held diagnostics. Only the publisher reads and writes it, and
  // the core calls the publisher for one compile at a time; a restore sets it before any compile.
  private Set<String> publishedPaths = Set.of();

  /// Creates the core for the selected site.
  EditorWorkspace(Config config) {
    this(config, CompileReports.NONE);
  }

  /// Creates the core for the selected site, telling `reports` of each compile it runs, hands on
  /// and binds, and of each buffer and context it accepts.
  EditorWorkspace(Config config, CompileReports reports) {
    this.config = config;
    this.reports = reports;
    var publisher =
        new Workspace.Publisher() {
          @Override
          public void publish(Workspace.Ready ready) {
            EditorWorkspace.this.publish(ready);
          }

          @Override
          public boolean identifies() {
            return reports.identifies();
          }

          @Override
          public void started(Workspace.Start start) {
            reports.started(start);
          }

          @Override
          public void ended(int run) {
            reports.ended(run);
          }

          @Override
          public void prepareBound(int compile, BoundSnapshot snapshot) {
            reports.prepareBound(compile, snapshot);
          }

          @Override
          public void bound(int compile, BoundSnapshot snapshot) {
            reports.bound(compile, snapshot);
          }

          @Override
          public void unblocked() {
            reports.unblocked();
          }
        };
    this.core = new Workspace(config.site(), config.context(), config.threads(), publisher);
  }

  /// Takes up where an ended session's workspace left off, before the first compile: the next
  /// compile publishes every path that one had published.
  void restore(Restart restart) {
    core.restore(restart.seed());
    publishedPaths = restart.published();
  }

  Engine engine() {
    return core.engine();
  }

  Path site() {
    return config.site();
  }

  Encoding encoding() {
    return config.encoding();
  }

  void start() {
    core.start();
  }

  void open(String path, OpenBuffers.Buffer buffer) {
    if (core.open(path, buffer)) {
      reports.accepted(path, buffer);
    }
  }

  void change(String path, OpenBuffers.Buffer buffer) {
    if (core.change(path, buffer)) {
      reports.accepted(path, buffer);
    }
  }

  void close(String path) {
    if (core.close(path)) {
      reports.closed(path);
    }
  }

  void save(String path) {
    core.save(path);
  }

  Optional<OpenBuffers.Buffer> buffer(String path) {
    return core.buffer(path);
  }

  void watchedChange(List<Path> paths) throws IOException {
    core.watchedChange(paths);
  }

  EditorContext.Selection context() {
    return core.context();
  }

  /// Accepts a context, and reports it when it changed the selection.
  EditorContext.Selection select(EditorContext.Request request) {
    int before = core.context().generation();
    EditorContext.Selection selected = core.select(request);
    if (selected.generation() != before) {
      reports.context(selected);
    }
    return selected;
  }

  void resynchronize() {
    core.resynchronize();
  }

  boolean resynchronizing() {
    return core.resynchronizing();
  }

  CompletableFuture<CompileResult> current() {
    return core.current();
  }

  CompletableFuture<Workspace.View> currentView() {
    return core.currentView();
  }

  Workspace.View view() {
    return core.view();
  }

  @Override
  public void close() {
    core.close();
  }

  /// Publishes a compile's diagnostics, clearing each path the previous compile published that this
  /// one has none for, then its status when the client asked for one.
  ///
  /// Each path and the compile's number are reported before the client is sent what they concern,
  /// so a process ended in between leaves its successor one more path to clear or one number
  /// skipped, never a path it does not know of or a number given twice.
  private void publish(Workspace.Ready ready) {
    CompileResult compile = ready.result();
    var publications =
        projection(ready)
            .project(
                compile.result().findings(),
                ready.explanations(),
                compile.versions(),
                publishedPaths);
    var published = new LinkedHashSet<String>();
    for (DiagnosticProjection.Publication publication : publications) {
      JsonValue value = publication.params().members().get("diagnostics");
      if (!(value instanceof JsonArray diagnostics)) {
        throw new IllegalStateException("diagnostic publication has no diagnostics array");
      }
      CompileChannel.Diagnostics some = CompileChannel.Diagnostics.NONE;
      if (!diagnostics.elements().isEmpty()) {
        published.add(publication.path());
        some = CompileChannel.Diagnostics.SOME;
        if (diagnostics.elements().stream()
            .anyMatch(item ->
                item instanceof JsonObject diagnostic
                    && (new JsonString(Code.SYNTAX.text()).equals(diagnostic.members().get("code"))
                        || new JsonString(Code.NUMBER_SYNTAX.text())
                            .equals(diagnostic.members().get("code"))))) {
          some = CompileChannel.Diagnostics.SYNTAX;
        }
      }
      reports.published(publication.path(), some);
      send(JsonRpc.notification("textDocument/publishDiagnostics", publication.params()));
    }
    publishedPaths = Set.copyOf(published);
    reports.compiled(ready.compile());

    if (config.status() == StatusNotifications.SEND) {
      send(
          JsonRpc.notification(
              "ae/status",
              StatusProjection.status(
                  ready.compile(), compile.context(), compile.versions(), compile.result())));
    }
  }

  /// The projection a ready compile's diagnostics were published with.
  DiagnosticProjection projection(Workspace.Ready ready) {
    EditorResult result = ready.result().result();
    var spans = new EditorProjection(result.sources(), this::uri, config.encoding());
    return new DiagnosticProjection(
        this::uri,
        place -> diagnosticRange(result, place),
        spans::range,
        new DiagnosticProjection.Stamp(ready.compile(), ready.result().context()));
  }

  /// Converts a finding's place and the shared lexer's token end into a protocol range.
  private JsonObject diagnosticRange(EditorResult result, Place.Position place) {
    EditorResult.Source captured =
        result
            .placed(place.path())
            .orElseThrow(
                () -> new IllegalStateException("finding has no captured source: " + place.path()));
    String source = new String(captured.bytes(), StandardCharsets.UTF_8);
    var positions = new SourcePositions(source, config.encoding());
    int offset = positions.engineOffset(place).orElseThrow();
    Position start = positions.atOffset(offset).orElseThrow();
    int codePoints = source.codePointCount(0, offset);
    Optional<EditorQuery.Range> token = engine().editorTokenRange(result, place.path(), codePoints);
    int endOffset = token.map(value -> source.offsetByCodePoints(0, value.end())).orElse(offset);
    Position end = positions.atOffset(endOffset).orElseThrow();
    return new JsonObject(Map.of("start", position(start), "end", position(end)));
  }

  /// Projects a zero-based line and character pair.
  private static JsonValue position(Position position) {
    return new JsonObject(
        Map.of(
            "line",
            new JsonInteger(position.line()),
            "character",
            new JsonInteger(position.character())));
  }

  String uri(String path) {
    return config.site().resolve(path).toUri().toString();
  }

  /// Sends a notification and preserves any output failure for the session boundary.
  private void send(JsonObject notification) {
    try {
      config.output().send(notification);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
