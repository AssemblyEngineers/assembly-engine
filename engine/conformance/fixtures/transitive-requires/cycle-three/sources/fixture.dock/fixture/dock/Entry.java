package fixture.dock;

import fixture.cove.api.Buoy;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.cove`, which this does not require. It reaches `fixture.cove` through
/// `fixture.bay`, which requires it, and `fixture.cove` requires this in turn. The class is
/// compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("dock_" + Buoy.word())));
  }
}
