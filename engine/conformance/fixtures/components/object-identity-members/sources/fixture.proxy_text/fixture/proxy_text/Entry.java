package fixture.proxy_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// The class of a proxy has a number in its text that depends on what proxies the run made before.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object type = ((Object) registry).getClass();
    type.toString();
  }
}
