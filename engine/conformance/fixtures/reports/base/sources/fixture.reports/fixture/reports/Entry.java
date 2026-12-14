package fixture.reports;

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
import java.util.List;

/// The component of the report fixtures. Each of its element kinds sets its `at` box to stone.
/// `shelf` has the contributors `summary` and `outline`, registered out of the order of their
/// names, `jumble` one whose map has its keys out of order, `bomb` one that throws, `fat` one whose
/// report is larger than a file may be, and `plain` has none.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    List<Member> at = List.of(new Member(Kind.AT, Member.Type.BOX));

    kind(registry, "shelf", at, body);
    kind(registry, "jumble", at, body);
    kind(registry, "bomb", at, body);
    kind(registry, "fat", at, body);
    kind(registry, "plain", at, body);

    report(registry, "shelf", "summary", Contribution.SUMMARY);
    report(registry, "shelf", "outline", Contribution.OUTLINE);
    report(registry, "jumble", "jumble", Contribution.JUMBLE);
    report(registry, "bomb", "bomb", Contribution.BOMB);
    report(registry, "fat", "fat", Contribution.FAT);
  }

  private static void kind(Registry registry, String name, List<Member> members, Role role) {
    registry.elementKind(
        new ElementKind(new Name(name), members, List.of(), List.of(), new Kind(role)));
  }

  private static void report(Registry registry, String kind, String name, int mode) {
    registry.report(
        new ReportDeclaration(new Name(kind), new Name(name), new Contribution(mode)));
  }
}
