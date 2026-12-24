package fixture.brokentext.floor;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.space.Side;

/// Registers a support condition with a block id that holds half of a surrogate pair.
public final class Floor implements Component {
  @Override
  public void register(Registry registry) {
    Name floor = new Name("floor");
    registry.elementKind(new ElementKind(floor));
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.supportCondition(
        new SupportCondition(
            floor,
            body,
            Side.DOWN,
            List.of("minecraft:\uD83D"),
            SupportCondition.SturdyFace.MEETS));
  }
}
