package fixture.transport.authoring;

import fixture.earthworks.internal.Spoil;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Names `Spoil`, which the engine part of `fixture.earthworks` holds and does not export, with a
/// class literal. `fixture.earthworks` is in this component's closure, so the class is out of reach
/// only because its package is not exported. The class is compiled from a stub.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Object spoil = Spoil.class;
  }
}
