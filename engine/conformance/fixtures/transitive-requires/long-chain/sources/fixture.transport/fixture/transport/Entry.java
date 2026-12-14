package fixture.transport;

import fixture.bedrock.api.Footing;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.bedrock`, three steps of `requires` away: this requires
/// `fixture.infrastructure`, which requires `fixture.earthworks`, which requires `fixture.bedrock`.
/// The class is compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("transport_" + Footing.word())));
  }
}
