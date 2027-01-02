package fixture.sockets.duplicate;

import fixture.sockets.music.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Offers in reverse spelling order, including a word that the first provider also offers.
public final class Duplicate implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("soft"), this);
    registry.offer(Tone.SOCKET, new Name("a_1"), this);
  }

  @Override
  public long pitch() {
    return 2;
  }
}
