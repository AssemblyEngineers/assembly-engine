package fixture.declares_finalize;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Counts the objects it allocates until the collector runs the finalizer of one, which happens at
/// a time that differs between runs, naming nothing the allow-list does not give.
public final class Entry implements Component {
  private static boolean finalized;

  @Override
  public void register(Registry registry) {
    finalized = false;
    int allocations = 0;
    while (!finalized) {
      new Entry();
      allocations++;
    }
    registry.elementKind(new ElementKind(new Name("gc_" + allocations)));
  }

  @Override
  @SuppressWarnings("removal")
  protected void finalize() {
    finalized = true;
  }
}
