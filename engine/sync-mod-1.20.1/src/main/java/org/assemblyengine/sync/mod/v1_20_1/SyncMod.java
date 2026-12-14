package org.assemblyengine.sync.mod.v1_20_1;

import net.fabricmc.api.DedicatedServerModInitializer;

/// The entry point Fabric calls on a dedicated server. It checks the configuration before the world
/// loads, so a server that cannot start the sync mod fails at once.
public final class SyncMod implements DedicatedServerModInitializer {
  @Override
  public void onInitializeServer() {
    SyncLifecycle.readConfig();
  }
}
