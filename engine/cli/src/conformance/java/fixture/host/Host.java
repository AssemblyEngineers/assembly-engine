package fixture.host;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The component that brings the drawing component into the site's binding.
public final class Host implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("mark")));
  }
}
