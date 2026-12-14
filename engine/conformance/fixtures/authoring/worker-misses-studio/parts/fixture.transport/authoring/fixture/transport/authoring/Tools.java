package fixture.transport.authoring;

import fixture.transport.studio.Panes;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Names `Panes`, which the studio part of this component's own jar holds, with a class literal.
/// The class is compiled from a stub.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Object panes = Panes.class;
  }
}
