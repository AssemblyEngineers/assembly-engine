package fixture.sockets.failure;

import fixture.sockets.music.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Offers sharp successfully and fails when the lowerer asks for its pitch.
public final class Failure implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("sharp"), this);
  }

  @Override
  public long pitch() {
    // The API rejects this name inside the provider's callback.
    return new Name("bad pitch").text().length();
  }
}
