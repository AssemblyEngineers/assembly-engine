package fixture.setnamed;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// A component built against level 0.5.9 that registers an element kind named `settings`, which is
/// the name of a kernel block type since that level, and one named `route`.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("settings")));
    registry.elementKind(new ElementKind(new Name("route")));
  }
}
