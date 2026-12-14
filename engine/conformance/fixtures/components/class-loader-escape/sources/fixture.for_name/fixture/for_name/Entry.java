package fixture.for_name;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    String found;
    try {
      Class.forName("java.lang.Object", false, null);
      found = "found";
    } catch (ClassNotFoundException e) {
      found = "missing";
    }
    registry.elementKind(new ElementKind(new Name(found)));
  }
}
