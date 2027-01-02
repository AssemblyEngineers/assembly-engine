package org.assemblyengine.engine.registry.socket;

import org.assemblyengine.engine.registry.SocketReplayTest.Radius;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// A second call on the same instance would reveal a reused calculation generation.
public final class Provider implements Component, Radius {
  private long calls;

  @Override
  public void register(Registry registry) {
    registry.offer(Radius.SOCKET, new Name("near"), this);
  }

  @Override
  public long distance() {
    return ++calls;
  }
}
