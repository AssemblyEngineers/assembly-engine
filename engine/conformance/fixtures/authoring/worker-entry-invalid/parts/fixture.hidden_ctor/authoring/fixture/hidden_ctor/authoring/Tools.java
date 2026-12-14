package fixture.hidden_ctor.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Public, but its constructor that takes no argument is not.
public final class Tools implements Authoring {
  Tools() {}

  @Override
  public void register(AuthoringRegistry registry) {}
}
