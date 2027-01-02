package fixture.thrower.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// An entry whose `register` uses a class that the test leaves out of the jar.
public final class Missing implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    new Absent().use(registry);
  }
}
