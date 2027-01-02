package fixture.tones.voices.engine;

import fixture.tones.engine.Music.Tone;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Voices implements Component {
  @Override
  public void register(Registry registry) {
    registry.offer(Tone.SOCKET, new Name("soft"), () -> 5);
  }
}
