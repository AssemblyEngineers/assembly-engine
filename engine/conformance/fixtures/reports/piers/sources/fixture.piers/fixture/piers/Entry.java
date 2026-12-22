package fixture.piers;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;

/// The component of the report fixtures that read what a plan replaces. Its one element kind,
/// `pier`, sets its `at` box to stone and has the contributor `water`.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));

    registry.elementKind(
        new ElementKind(
            new Name("pier"),
            List.of(new Member(Pier.AT, Member.Type.BOX)),
            List.of(),
            List.of(),
            new Pier(body)));
    registry.report(new ReportDeclaration(new Name("pier"), new Name("water"), new Water()));
  }
}
