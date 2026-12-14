package fixture.pair_hash;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Declares `hashCode`, a way to a value that differs between runs, which the last rule of the
/// components contract's order refuses.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("pair_hash")));
  }

  @Override
  public int hashCode() {
    return 1;
  }
}
