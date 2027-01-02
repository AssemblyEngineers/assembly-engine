package org.assemblyengine.engine;

import java.util.Optional;
import org.assemblyengine.engine.apply.Verifier;
import org.assemblyengine.engine.command.BuildCheck;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;

/// The checked world establishes the store. Only a receipt can select an assembly in that store.
public final class CheckBuild {
  private CheckBuild() {}

  /// Preserve the ordinary reader and verdict.
  public static BuildCheck run(WorldView world, String receipt, DigestPrefix snapshot)
      throws EngineIoException {
    if (world instanceof WorldLayout ordinary
        && !ordinary.features().contains(WorldFormat.SHARED_CLAIMS)) {
      return new BuildCheck(new Engine(ordinary).check(receipt, snapshot), Optional.empty());
    }
    if (world instanceof OpenedWorld shared
        && shared.features().contains(WorldFormat.SHARED_CLAIMS)) {
      return Verifier.verifyShared(shared, receipt, snapshot);
    }
    throw new IllegalArgumentException("Expected a validated world.");
  }
}
