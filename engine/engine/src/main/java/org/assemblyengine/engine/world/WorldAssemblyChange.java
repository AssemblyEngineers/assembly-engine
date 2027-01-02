package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.command.AssemblyConfirmation;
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
      AssemblyConfirmation confirmation,
      Progress progress)
      throws IOException {
    OpenedWorld.checkAssembly(assembly, dimension, bounds);
    var report =
        AddAssembly.change(
            OpenedWorld.readAll(root).getFirst(),
            assembly,
            dimension,
            bounds,
            confirmation,
            progress);
    return new WorldAssemblyChange(report.data(), report.text());
  }

  /// Preview or confirm removal of an absent assembly's protections.
  public static WorldAssemblyChange drop(
      Path root, String assembly, AssemblyConfirmation confirmation) throws IOException {
    OpenedWorld.checkAssemblyName(assembly);
    var report =
        DropProtections.change(OpenedWorld.readAll(root).getFirst(), assembly, confirmation);
    return new WorldAssemblyChange(report.data(), report.text());
  }
}
