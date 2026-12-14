package fixture.o_component_entry.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// An abstract entry, which the worker cannot construct.
public abstract class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {}
}
