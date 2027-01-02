package org.assemblyengine.engine.world;

import java.util.OptionalInt;
import java.util.function.Consumer;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.SharedPlanReport;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SharedPlanCommand;

/// Select the assembly and run the shared planning operation.
public final class WorldPlanning {
  private WorldPlanning() {}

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
