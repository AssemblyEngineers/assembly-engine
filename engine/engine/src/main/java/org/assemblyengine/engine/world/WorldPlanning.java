package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.OptionalInt;
import java.util.function.Consumer;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.SharedPlanReport;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SharedPlanCommand;

/// Select the assembly and run the shared planning operation.
public final class WorldPlanning {
  private WorldPlanning() {}

  /// Keep ordinary planning on its single-assembly layout. A shared world requires the exact
  /// selected assembly even when the command runs inside a different assembly's directory.
  public static WorldView discover(Path directory, String assembly) throws IOException {
    var views = OpenedWorld.discoverAll(directory);
    var first = views.getFirst();
    if (!first.features().contains(WorldFormat.SHARED_CLAIMS)) return WorldLayout.checked(first);
    for (var view : views) {
      if (view.assembly().equals(assembly)) return view;
    }
    throw new WorldView.UnknownAssembly(assembly);
  }

  /// Preview without a writer, or publish the comparison and its coverage and protections.
  public static SharedPlanReport run(
      WorldView selected,
      DigestPrefix snapshot,
      DigestPrefix registry,
      OptionalInt stage,
      SharedPlanReport.Mode mode,
      Runnable beforeWrite,
      Consumer<EditorResult> capture)
      throws EngineIoException {
    return SharedPlanCommand.run(selected, snapshot, registry, stage, mode, beforeWrite, capture);
  }
}
