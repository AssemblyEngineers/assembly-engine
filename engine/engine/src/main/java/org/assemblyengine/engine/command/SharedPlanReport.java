package org.assemblyengine.engine.command;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SharedPlanCommand;

/// The review of a single shared comparison. Ordinary findings keep their command rendering.
public record SharedPlanReport(
    boolean refused, List<Finding> findings, JsonObject details, String text) {
  public SharedPlanReport {
    findings = List.copyOf(findings);
  }

  /// Keep ordinary planning on its single-assembly layout. A shared world requires the exact
  /// selected assembly even when the command runs inside a different assembly's directory.
  public static WorldView discover(Path directory, String assembly) throws IOException {
    var views = OpenedWorld.discoverAll(directory);
    var first = views.getFirst();
    if (!first.features().contains(WorldFormat.SHARED_CLAIMS)) return WorldLayout.checked(first);
    for (var view : views) {
      if (view.assembly().equals(assembly)) return view;
    }
    throw new WorldView.Invalid(
        "world.ae",
        "The world has no assembly named " + assembly + ". Run ae world inspect.");
  }

  /// Preview without a writer, or publish the comparison and its coverage and protections.
  public static SharedPlanReport run(
      WorldView selected,
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      boolean preview,
      Runnable beforeWrite)
      throws EngineIoException {
    return SharedPlanCommand.run(selected, snapshot, registry, stage, preview, beforeWrite);
  }
}
