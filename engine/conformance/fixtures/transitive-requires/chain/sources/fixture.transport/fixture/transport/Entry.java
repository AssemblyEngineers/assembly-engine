package fixture.transport;

import fixture.earthworks.api.Grade;
import fixture.infrastructure.api.Link;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.infrastructure`, which this requires, and one of `fixture.earthworks`,
/// which `fixture.infrastructure` requires and this does not. The second is compiled from a stub
/// that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("transport_" + Grade.word())));
    registry.elementKind(new ElementKind(new Name("transport_" + Link.word())));
  }
}
