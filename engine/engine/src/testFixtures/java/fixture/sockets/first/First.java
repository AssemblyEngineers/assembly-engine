package fixture.sockets.first;

import fixture.sockets.music.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Offers a_1 at position one.
public final class First implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("a_1"), this);
  }

  @Override
  public long pitch() {
    return 1;
  }
}
