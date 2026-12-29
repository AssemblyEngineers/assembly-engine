package fixture.host;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The component that brings the drawing component into the site's binding.
public final class Host implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("mark")));
    registry.settings(
        new SettingsDeclaration(
            new Name("scale"), List.of(Member.optional(new Name("unit"), Member.Type.INTEGER))));
  }
}
