package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.ActivationPublication;
import org.jspecify.annotations.Nullable;

/// An activation decision closes the root before discovery can issue a view.
public final class WorldSettlement {
  private final Path root;
  private final @Nullable WorldView layout;

  private WorldSettlement(Path root, @Nullable WorldView layout) {
    this.root = root;
    this.layout = layout;
  }

  /// Only the exact root may resume activation. Ordinary settlement can still find a world above.
  public static WorldSettlement select(Path directory) throws IOException {
    var root = OpenedWorld.checkedDirectory(directory);
    if (OpenedWorld.activationPending(root)) {
      // An inner directory must not acquire recovery authority over an enclosing world.
      if (OpenedWorld.enclosingRoot(root).filter(root::equals).isEmpty()) {
        throw new WorldView.Invalid(
            OpenedWorld.ACTIVATION, "Run ae world settle at the exact world root.");
      }
      return new WorldSettlement(root, null);
    }
    var layout = WorldLayout.discoverForSettlement(directory);
    return new WorldSettlement(layout.root(), layout);
  }

  /// The directory against which all settlement paths are resolved.
  public Path root() {
    return root;
  }

  /// Report whether this attempt did work, preserving the ordinary command's finished event.
  public Outcome<Boolean> settle(String servers) throws EngineIoException {
    if (layout == null) return ActivationPublication.settle(root);
    if (layout instanceof OpenedWorld shared) {
      return SharedSettlement.settle(shared, servers).map(SharedSettlement.Result::changed);
    }
    return Engine.settle(layout, servers).map(_ -> true);
  }
}
