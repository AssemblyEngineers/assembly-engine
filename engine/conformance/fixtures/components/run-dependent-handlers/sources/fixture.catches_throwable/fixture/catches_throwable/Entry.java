package fixture.catches_throwable;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Counts how deep the stack goes before it runs out, which differs between runs, by taking the
/// error in a handler of `Throwable` and naming nothing the allow-list does not give.
public final class Entry implements Component {
  private static int depth;

  @Override
  public void register(Registry registry) {
    depth = 0;
    try {
      down();
    } catch (Throwable ignored) {
      // The depth is what the error ended.
    }
    registry.elementKind(new ElementKind(new Name("stack_" + depth)));
  }

  private static void down() {
    depth++;
    down();
  }
}
