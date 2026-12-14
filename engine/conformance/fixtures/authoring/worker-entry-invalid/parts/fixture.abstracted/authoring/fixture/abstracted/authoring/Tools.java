package fixture.abstracted.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Abstract, so the worker cannot construct it.
public abstract class Tools implements Authoring {
  public Tools() {}

  @Override
  public void register(AuthoringRegistry registry) {}
}
