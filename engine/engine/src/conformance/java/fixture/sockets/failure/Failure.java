package fixture.sockets.failure;

import fixture.sockets.music.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Failure implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("sharp"), this);
  }

  @Override
  public long pitch() {
    throw new IllegalArgumentException("bad pitch");
  }
}
