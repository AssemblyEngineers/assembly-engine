package fixture.strict_random;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("strict_random")));
  }

  // The one member of `StrictMath` that the allow-list leaves out.
  static double draw() {
    return StrictMath.random();
  }
}
