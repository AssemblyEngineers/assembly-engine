package fixture.via_interface.authoring;

import org.assemblyengine.authoring.api.AuthoringRegistry;

/// An `Authoring` through `Plugin`, an interface the part holds.
public final class Tools implements Plugin {
  @Override
  public void register(AuthoringRegistry registry) {}
}
