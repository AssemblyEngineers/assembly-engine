package fixture.earthworks;

import fixture.infrastructure.api.Link;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Names `Link`, which `fixture.infrastructure` exports, with a class literal. `fixture.infrastructure`
/// requires this component, and this does not require it, so it is joined to this component in the
/// lock and outside its closure. The class literal throws when it runs. The class is compiled from a
/// stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object link = Link.class;
  }
}
