package fixture.rules;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import java.util.List;

/// The component of the extension rule fixtures. Each of its element kinds sets its `at` box to
/// stone; `slab` has the rules `east` and `far`, which look for stone beside the box, `crash` has a
/// rule that throws, `peek` has a rule that reads past its margin, `tally` has a rule that counts
/// its calls, and `plain` has no rule. `latch` has a rule that throws too, under a scoped role, so
/// that an element of it can be held as claimed.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Role scoped =
        registry.role(new RoleDeclaration(new Name("latch"), SpatialClass.BODY, Scope.SCOPED));
    List<Member> at = List.of(new Member(Kind.AT, Member.Type.BOX));

    kind(registry, "slab", at, body);
    kind(registry, "crash", at, body);
    kind(registry, "peek", at, body);
    kind(registry, "plain", at, body);
    kind(registry, "tally", at, body);
    kind(registry, "latch", at, scoped);

    rule(registry, "slab", "far", 3, Check.FAR);
    rule(registry, "slab", "east", 1, Check.EAST);
    rule(registry, "crash", "boom", 1, Check.BOOM);
    rule(registry, "peek", "outside", 1, Check.OUTSIDE);
    rule(registry, "tally", "count", 1, Check.COUNT);
    rule(registry, "latch", "boom", 1, Check.BOOM);
  }

  private static void kind(Registry registry, String name, List<Member> members, Role role) {
    registry.elementKind(
        new ElementKind(new Name(name), members, List.of(), List.of(), new Kind(role)));
  }

  private static void rule(Registry registry, String kind, String name, int margin, int mode) {
    registry.rule(new RuleDeclaration(new Name(kind), new Name(name), margin, new Check(mode)));
  }
}
