package fixture.object_parameter;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}

  static String join(String text) {
    return "x" + text;
  }
}
