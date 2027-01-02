package fixture.tones.voices.engine;

import fixture.tones.engine.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The Engine provider places a soft note at X 5.
public final class Voices implements Component, Tone {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("soft"), this);
  }

  @Override
  public long position() {
    return 5;
  }
}
