package fixture.constructed.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Its one constructor takes an argument, so the worker has none to call.
public final class Tools implements Authoring {
  public Tools(String name) {}

  @Override
  public void register(AuthoringRegistry registry) {}
}
