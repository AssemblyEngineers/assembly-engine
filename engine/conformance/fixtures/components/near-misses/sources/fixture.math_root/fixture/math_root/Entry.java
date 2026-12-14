package fixture.math_root;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("math_root")));
  }

  // `Math` is not on the allow-list, where `StrictMath` is: the runtime may compute it another way.
  static double root(double value) {
    return Math.sqrt(value);
  }
}
