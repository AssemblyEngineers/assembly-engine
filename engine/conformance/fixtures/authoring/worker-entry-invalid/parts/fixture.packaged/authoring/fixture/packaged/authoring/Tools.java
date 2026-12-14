package fixture.packaged.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Not public, though its constructor is.
final class Tools implements Authoring {
  public Tools() {}

  @Override
  public void register(AuthoringRegistry registry) {}
}
