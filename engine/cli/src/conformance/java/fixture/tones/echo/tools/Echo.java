package fixture.tones.echo.tools;

import fixture.tones.authoring.Music.Voice;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.extension.api.Name;

/// The interface is visible through a bridge that alone requires the owner.
public final class Echo implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.offer(Voice.SOCKET, new Name("clear"), () -> 2);
  }
}
