package fixture.probe;

import fixture.base.internal.Hidden;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Names a class in a package that `fixture.base`, which this requires, does not export. The class
/// literal throws when it runs, since this class's loader looks for it only in its own jar.
public final class Probe implements Component {
  @Override
  public void register(Registry registry) {
    Object internal = Hidden.class;
  }
}
