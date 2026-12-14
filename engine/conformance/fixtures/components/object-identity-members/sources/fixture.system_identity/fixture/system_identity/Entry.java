package fixture.system_identity;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    int hash = System.identityHashCode(new Object());
    registry.elementKind(new ElementKind(new Name("hash_" + (hash & 1))));
  }
}
