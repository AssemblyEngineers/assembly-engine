package fixture.positioned;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import java.util.List;

/// The component of the finding positions fixtures. Its kinds `slab` and `crowd` set their `at` box
/// to stone and have a `PositionedRule` each, `grounded` and `crowded`, that return the same
/// problems for every element. Its kinds `lintel`, `post`, `stub` and `rail` set nothing: the first
/// three refuse with a message, with none and with an empty one, and `rail` names a mark of `lintel`,
/// so it depends on a refused element. `track` sweeps a rail with the slot `posts`, and the part
/// kind `peg` refuses with a message.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    List<Member> at = List.of(new Member(Kind.AT, Member.Type.BOX));
    List<Member> ends =
        List.of(new Member(Kind.START, Member.Type.BOX), new Member(Kind.END, Member.Type.BOX));

    kind(registry, "slab", at, new Kind(body, Kind.SOLID));
    kind(registry, "crowd", at, new Kind(body, Kind.SOLID));
    kind(registry, "lintel", List.of(), new Kind(body, Kind.REASONED));
    kind(registry, "post", List.of(), new Kind(body, Kind.BARE));
    kind(registry, "stub", List.of(), new Kind(body, Kind.EMPTY));
    kind(registry, "rail", List.of(), new Kind(body, Kind.RAIL));
    kind(registry, "track", ends, new Kind(body, Kind.TRACK));
    registry.partKind(new PartKind(new Name("peg"), List.of(), new Fitting()));

    rule(registry, "slab", "grounded", Problems.GROUNDED);
    rule(registry, "crowd", "crowded", Problems.CROWDED);
  }

  private static void kind(Registry registry, String name, List<Member> members, Kind lowerer) {
    registry.elementKind(
        new ElementKind(new Name(name), members, List.of(), List.of(), lowerer));
  }

  private static void rule(Registry registry, String kind, String name, int mode) {
    registry.rule(new RuleDeclaration(new Name(kind), new Name(name), 1, new Problems(mode)));
  }
}
