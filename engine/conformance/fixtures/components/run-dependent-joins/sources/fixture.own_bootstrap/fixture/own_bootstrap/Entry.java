package fixture.own_bootstrap;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    boot();
  }

  static String boot() {
    return "x" + text();
  }

  private static String text() {
    return "y";
  }
}
