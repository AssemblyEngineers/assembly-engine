package fixture.probe;

import fixture.other.api.Thing;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Names a class that `fixture.other` exports, which this does not require. The class literal
/// throws when it runs, since this class's loader looks for it only in its own jar. The class is
/// compiled from a stub that no jar holds.
public final class Probe implements Component {
  @Override
  public void register(Registry registry) {
    Object other = Thing.class;
  }
}
