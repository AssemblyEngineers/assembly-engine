package org.assemblyengine.lsp;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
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
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    try (var workspace =
        new Workspace(
            site, EditorContext.start(inputs), new Workspace.Threads(timer, workers), _ -> {})) {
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
