package fixture.catches_error;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Takes an error in a handler of `Error`, a class the allow-list does not give.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    try {
      register(registry);
    } catch (Error ignored) {
      // Nothing is done with the error.
    }
  }
}
