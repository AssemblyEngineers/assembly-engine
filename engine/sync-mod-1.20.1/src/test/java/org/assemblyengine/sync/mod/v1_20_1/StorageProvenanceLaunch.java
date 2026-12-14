package org.assemblyengine.sync.mod.v1_20_1;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.knot.Knot;

/// Boots the transformer in an isolated process without launching a game server or client.
public final class StorageProvenanceLaunch {
  private StorageProvenanceLaunch() {}

  /// Loads the checks through the transformed classloader before any game storage classes load.
  public static void main(String[] args) throws ReflectiveOperationException {
    ClassLoader transformed = new Knot(EnvType.SERVER).init(new String[0]);
    try {
      var run =
          transformed
              .loadClass("org.assemblyengine.sync.mod.v1_20_1.StorageProvenanceChecks")
              .getDeclaredMethod("run", String.class);
      run.setAccessible(true);
      run.invoke(null, args[0]);
    } finally {
      transformed.loadClass("net.minecraft.Util").getMethod("shutdownExecutors").invoke(null);
    }
  }
}
