package fixture.sockets.third;

import fixture.sockets.music.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Adds a third provider for a_1 to the conflict.
public final class Third implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("a_1"), this);
  }

  @Override
  public long pitch() {
    return 3;
  }
}
