package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.serve.JobLedger;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;

/// The worker and its front share the job namespace selected before either starts.
record JobPaths(Path root, String store, @Nullable WorldLayout layout) {
  /// Direct callers with original fixtures retain their explicit store.
  static JobPaths original(Path root) {
    return new JobPaths(root, ".ae", null);
  }

  /// Use the same physical root for the worker, the offer URIs and acceptance replay. A parent
  /// directory may have a second spelling even when the world itself is an ordinary directory.
  static JobPaths world(WorldLayout layout) throws IOException {
    Path real = layout.root().toRealPath();
    if (!real.equals(layout.root())) layout = WorldLayout.open(real);
    return new JobPaths(layout.root(), layout.store().getFileName().toString(), layout);
  }

  /// A worker can receive an original direct capture or a verified world capture.
  static JobPaths captured(Path root, ToolBinding binding) throws IOException {
    return binding.sources().containsKey("world.ae")
        ? world(WorldLayout.open(root))
        : original(root);
  }

  /// The front and the child must agree on the same root before checking the evidence.
  Engine engine() {
    return layout == null ? new Engine(root) : new Engine(layout);
  }

  /// Hold the ledger in that same namespace for the job's lifetime.
  JobLedger ledger() throws IOException {
    return layout == null ? JobLedger.open(root) : JobLedger.openWorld(layout);
  }

  /// Private component data belongs to the selected assembly.
  Path assembly() {
    return layout == null ? root : root.resolve(layout.assembly());
  }

  /// For an extension's local path check, include only open paths beneath this assembly.
  java.util.Set<String> localDocuments(java.util.Set<String> open) {
    if (layout == null) return open;
    String prefix = layout.assembly() + "/";
    return open.stream()
        .filter(path -> path.startsWith(prefix))
        .map(path -> path.substring(prefix.length()))
        .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
  }

  /// The directory in the visible result and all staged file references.
  String relative(String job) {
    return store + "/jobs/" + job + "/";
  }

  /// The directory the front registered and is responsible for removing.
  Path directory(String job) {
    return root.resolve(relative(job));
  }
}
