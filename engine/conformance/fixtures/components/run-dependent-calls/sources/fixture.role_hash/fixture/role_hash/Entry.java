package fixture.role_hash;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;

/// The hash code of a record of the API that holds enums takes in their identity hashes.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry
        .role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED))
        .hashCode();
  }
}
