package org.assemblyengine.sync.mod.v1_20_1;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// Starts the game's registries before a test class runs, as `@ExtendWith(GameBootstrap.class)`.
/// The game's blocks exist only once it is bootstrapped, so a class whose constants hold blocks
/// calls [#run] from a static initializer instead.
final class GameBootstrap implements BeforeAllCallback {
  /// Detects the game version and bootstraps its registries, which is safe to repeat.
  static void run() {
    SharedConstants.tryDetectVersion();
    Bootstrap.bootStrap();
  }

  @Override
  public void beforeAll(@NonNull ExtensionContext context) {
    run();
  }
}
