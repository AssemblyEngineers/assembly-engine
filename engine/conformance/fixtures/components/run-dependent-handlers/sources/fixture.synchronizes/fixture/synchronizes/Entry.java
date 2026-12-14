package fixture.synchronizes;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Holds a monitor over a call, which `javac` writes with a handler with no catch type that
/// releases the monitor as an error leaves, and names nothing the allow-list does not give.
public final class Entry implements Component {
  private static final Object LOCK = new Object();

  @Override
  public void register(Registry registry) {
    synchronized (LOCK) {
      registry.elementKind(new ElementKind(new Name("held")));
    }
  }
}
