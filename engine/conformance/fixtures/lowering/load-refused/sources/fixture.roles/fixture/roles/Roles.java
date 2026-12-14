package fixture.roles;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;

/// A component whose roles the registry refuses: one name declared three times with different
/// classes and scopes.
public final class Roles implements Component {
  @Override
  public void register(Registry registry) {
    Name frame = new Name("frame");
    registry.role(new RoleDeclaration(frame, SpatialClass.BODY, Scope.UNSCOPED));
    registry.role(new RoleDeclaration(frame, SpatialClass.EARTH, Scope.UNSCOPED));
    registry.role(new RoleDeclaration(frame, SpatialClass.BODY, Scope.SCOPED));
    registry.elementKind(new ElementKind(new Name("panel")));
  }
}
