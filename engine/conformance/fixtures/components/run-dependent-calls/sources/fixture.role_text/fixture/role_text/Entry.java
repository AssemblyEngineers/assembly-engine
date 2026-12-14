package fixture.role_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry
        .role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED))
        .toString();
  }
}
