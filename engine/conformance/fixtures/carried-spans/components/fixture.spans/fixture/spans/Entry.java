package fixture.spans;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;

/// The component of the carried span plan fixtures. A `deck` sets its `at` box to stone and has a
/// span over each of the boxes `span` and `second_span` the design gives it, labeled by which of
/// the two it is. A `bridge` sets its `at` box to stone and carries the element its `carries`
/// member names over the box `over`.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Member at = new Member(Deck.AT, Member.Type.BOX);

    registry.elementKind(
        new ElementKind(
            new Name("deck"),
            List.of(
                at,
                Member.optional(Deck.SPAN, Member.Type.BOX),
                Member.optional(Deck.SECOND_SPAN, Member.Type.BOX)),
            List.of(),
            List.of(),
            new Deck(body)));
    registry.elementKind(
        new ElementKind(
            new Name("bridge"),
            List.of(
                at,
                new Member(Bridge.CARRIES, Member.Type.ELEMENT),
                new Member(Bridge.OVER, Member.Type.BOX)),
            List.of(),
            List.of(),
            new Bridge(body)));
  }
}
