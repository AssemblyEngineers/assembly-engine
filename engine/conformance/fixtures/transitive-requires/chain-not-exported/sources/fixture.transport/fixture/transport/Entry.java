package fixture.transport;

import fixture.earthworks.internal.Spoil;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Names `Spoil`, which `fixture.earthworks` holds and does not export, with a class literal.
/// `fixture.earthworks` is in this component's closure through `fixture.infrastructure`, so the
/// class is out of reach only because its package is not exported. The class literal throws when it
/// runs. The class is compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object spoil = Spoil.class;
  }
}
