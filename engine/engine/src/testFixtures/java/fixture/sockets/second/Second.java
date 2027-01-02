package fixture.sockets.second;

import fixture.sockets.music.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Offers a2 at position zero.
public final class Second implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("a2"), this);
  }

  @Override
  public long pitch() {
    return 0;
  }
}
