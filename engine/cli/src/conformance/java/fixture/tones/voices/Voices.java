package fixture.tones.voices;

import fixture.tones.authoring.Music.Voice;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.extension.api.Name;

public final class Voices implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.offer(Voice.SOCKET, new Name("soft"), () -> 1);
  }

  public static final class Extra implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {
      new Voices().register(registry);
      registry.offer(Voice.SOCKET, new Name("clear"), () -> 2);
    }
  }

  public static final class Silent implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {}
  }
}
