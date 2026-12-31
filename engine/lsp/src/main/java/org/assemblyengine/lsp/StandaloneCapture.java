package org.assemblyengine.lsp;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// Captures one saved-site compile and its binding from the same workspace publication.
public final class StandaloneCapture {
  private StandaloneCapture() {}

  /// A compile, the checkpoint it bound when binding succeeded, and the canonical member texts of
  /// each extension element's digests, which the checkpoint does not carry.
  public record Captured(
      EditorResult result, Optional<JsonObject> checkpoint, Map<String, byte[]> texts) {
    /// Copies the texts.
    public Captured {
      texts = Map.copyOf(texts);
    }
  }

  /// Compiles the saved site once with the given selections and retains that publication.
  public static Captured compile(Path site, EditorInputs inputs)
      throws InterruptedException, ExecutionException {
    return compile(site, inputs, Map.of());
  }

  /// Compiles the site with these design texts standing in place of its files, as an editor that
  /// has them open would, and retains that publication.
  ///
  /// @param designs the text of each replaced or added design file, by its path under the site
  public static Captured compile(Path site, EditorInputs inputs, Map<String, String> designs)
      throws InterruptedException, ExecutionException {
    return compile(new Engine(site), inputs, designs);
  }

  /// Use the caller's selected world for the entire saved-site publication.
  public static Captured compile(Engine engine, EditorInputs inputs, Map<String, String> designs)
      throws InterruptedException, ExecutionException {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    try (var workspace =
        new Workspace(
            engine, EditorContext.start(inputs), new Workspace.Threads(timer, workers), _ -> {})) {
      designs.forEach((path, text) -> workspace.open(path, new OpenBuffers.Buffer(1, text)));
      workspace.start();
      var view = workspace.currentView().get();
      var ready = (Workspace.Ready) view.stage();
      var texts = new TreeMap<String, byte[]>();
      view.bound()
          .flatMap(BoundSnapshot::authoring)
          .ifPresent(capture ->
              capture.texts().forEach((name, source) -> texts.put(name, source.bytes())));
      return new Captured(ready.result().result(), view.bound().map(CheckpointCodec::write), texts);
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
    }
  }
}
