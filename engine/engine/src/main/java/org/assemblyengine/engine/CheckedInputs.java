package org.assemblyengine.engine;

import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.CapturedPhysics;
import org.assemblyengine.engine.plan.CapturedRegistration;
import org.assemblyengine.engine.solve.CapturedSolverInputs;

/// Internal to the standalone worker. Holds the checked archives and world of one checkpoint, with
/// no executable registration retained.
public final class CheckedInputs {
  private final Supplier<Optional<CapturedSolverInputs>> factory;

  private CheckedInputs(Supplier<Optional<CapturedSolverInputs>> factory) {
    this.factory = factory;
  }

  /// Checks the components and captured world before preparing any solver.
  public static Optional<CheckedInputs> read(
      EditorResult.RegisteredLoad load,
      EditorResult.Metadata metadata,
      EditorResult.SiteConstraints constraints)
      throws EngineIoException {
    var registration = CapturedRegistration.checked(load, metadata);
    if (registration.isEmpty()) return Optional.empty();
    return CapturedPhysics.checked(constraints)
        .map(world -> new CheckedInputs(() -> registration.orElseThrow().get().map(world)));
  }

  /// Creates an isolated generation for a listing or a single job.
  public Optional<CapturedSolverInputs> fresh() {
    return factory.get();
  }
}
