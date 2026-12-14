package fixture.transport.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.engine.Engine;

/// Names `Engine`, a class of the engine outside the two APIs, with a class literal. The worker's
/// own classes include the engine's, and a part's class loader does not find them. The class is
/// compiled from a stub.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Object engine = Engine.class;
  }
}
