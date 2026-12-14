package fixture.finally_block;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Registers the depth the stack reached before it ran out, from a `finally` block that runs as the
/// error leaves, which `javac` writes as a handler with no catch type.
public final class Entry implements Component {
  private static int depth;

  @Override
  public void register(Registry registry) {
    depth = 0;
    try {
      down();
    } finally {
      registry.elementKind(new ElementKind(new Name("stack_" + depth)));
    }
  }

  private static void down() {
    depth++;
    down();
  }
}
