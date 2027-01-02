package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.AddAssembly;
import org.assemblyengine.engine.plan.DropProtections;
import org.assemblyengine.extension.api.space.Box;

/// The two renderings of one checked, file-only operation at an exact world root.
public record WorldAssemblyChange(JsonObject data, String text) {
  /// Only a successful comparison has a fingerprint.
  public boolean refused() {
    return !data.members().containsKey("fingerprint");
  }

  /// Preview an addition or confirm the supplied fingerprint. Only the first addition reports
  /// activation progress.
  public static WorldAssemblyChange add(
      Path root,
      String assembly,
      String dimension,
      Box bounds,
      Optional<String> confirmation,
      Progress progress)
      throws IOException {
    OpenedWorld.checkAssembly(assembly, dimension, bounds);
    return AddAssembly.change(
        OpenedWorld.readAll(root).getFirst(), assembly, dimension, bounds, confirmation, progress);
  }

  /// Preview or confirm removal of an absent assembly's protections.
  public static WorldAssemblyChange drop(
      Path root, String assembly, Optional<String> confirmation) throws IOException {
    OpenedWorld.checkAssemblyName(assembly);
    return DropProtections.change(OpenedWorld.readAll(root).getFirst(), assembly, confirmation);
  }
}
