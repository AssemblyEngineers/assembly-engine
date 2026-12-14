package fixture.cove;

import fixture.bay.api.Anchor;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.bay`, which this does not require. It reaches `fixture.bay` through
/// `fixture.dock`, which requires it, and `fixture.bay` requires this in turn. The class is
/// compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("cove_" + Anchor.word())));
  }
}
