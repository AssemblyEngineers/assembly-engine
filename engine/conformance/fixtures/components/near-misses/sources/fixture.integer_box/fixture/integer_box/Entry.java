package fixture.integer_box;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("integer_box")));
  }

  // The box of an `int`, whose shared boxes are a setting of the Java runtime that `==` shows.
  static boolean same(int value) {
    Integer first = value;
    Integer second = value;
    return first == second;
  }
}
