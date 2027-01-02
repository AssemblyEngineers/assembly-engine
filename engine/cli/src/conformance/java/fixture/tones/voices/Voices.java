package fixture.tones.voices;

import fixture.tones.authoring.Music.Voice;
import java.util.Objects;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.extension.api.Name;

/// The provider checks its own loader context inside the solver's call.
public final class Voices implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.offer(
        Voice.SOCKET,
        new Name("soft"),
        () -> {
          if (!Objects.equals(
              Thread.currentThread().getContextClassLoader(), Voices.class.getClassLoader())) {
            throw new IllegalStateException("wrong provider context");
          }
          return 1;
        });
  }

  /// An additional word has no matching Engine offer.
  public static final class Extra implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {
      new Voices().register(registry);
      registry.offer(Voice.SOCKET, new Name("clear"), () -> 2);
    }
  }

  /// The Engine offer has no matching authoring offer.
  public static final class Silent implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {}
  }
}
