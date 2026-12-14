package fixture.bay;

import fixture.dock.api.Berth;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.dock`, which this does not require. It reaches `fixture.dock` through
/// `fixture.cove`, which requires it, and `fixture.dock` requires this in turn. The class is
/// compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("bay_" + Berth.word())));
  }
}
