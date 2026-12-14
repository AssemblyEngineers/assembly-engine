package org.assemblyengine.engine.plan.core;

import java.util.Objects;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.world.WorldFault;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;

/// The engine's calls into the world module that can break one of its invariants. A broken
/// invariant there is a fault of the engine's run like any other, so each call turns the world's
/// fault into the engine's with the same invariant and message, and the command line reports it as
/// it reports the engine's own.
public final class WorldFaults {
  private WorldFaults() {}

  /// The view of a snapshot's tiles.
  ///
  /// @throws EngineFault when two tiles hold one chunk
  public static SnapshotView view(SnapshotTiles snapshot) {
    return engine(() -> new SnapshotView(snapshot));
  }

  /// What a call into the world module returns.
  ///
  /// @throws EngineFault when the call breaks an invariant of the world module
  public static <T> T engine(Supplier<T> call) {
    try {
      return call.get();
    } catch (WorldFault fault) {
      throw new EngineFault(
          fault.invariant(), Objects.requireNonNullElse(fault.getMessage(), ""), fault);
    }
  }
}
