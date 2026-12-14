package fixture.timelimit;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import java.util.List;

/// The component of the plan time limit fixtures. `slab` sets its `at` box to stone and returns,
/// and `spin` takes the same member and never returns from its lowerer, so a plan of a design
/// with a `spin` element ends only when the process does.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    List<Member> at = List.of(new Member(Kind.AT, Member.Type.BOX));

    registry.elementKind(
        new ElementKind(new Name("slab"), at, List.of(), List.of(), new Kind(body)));
    registry.elementKind(
        new ElementKind(new Name("spin"), at, List.of(), List.of(), new Spin()));
  }
}
