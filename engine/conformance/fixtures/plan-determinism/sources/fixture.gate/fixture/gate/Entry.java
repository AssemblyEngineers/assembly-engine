package fixture.gate;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SeamCondition;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.read.Read;

/// The component of the plan determinism fixture, built against level 0.5.9. It declares every
/// addition to the extension API that a component can declare, so one plan of a site that uses it
/// runs each of them:
///
/// - the group of settings `corridor`: a required integer, an optional number, an optional choice,
///   an optional resource id and an optional list of records;
/// - the kind `deck`, with a box, an optional list of positions, two numbers (one optional), an
///   optional choice, an optional resource id, a list of records, an optional list of elements, an
///   optional data file and an optional element. It reads the feature, the facet and the digest of
///   each element of the list, the digest of the other element and the bytes of the file, and its
///   lowerer gives a solid, a `Form.Terminal` and cells, working in the collections and
///   `StrictMath` that the allow-list gives. Its seam condition is met by the kind `abutment`, and
///   its positioned rule `level` finds a deck too steep for the clearance of the settings;
/// - the kind `abutment`, which publishes the feature `top`;
/// - the kind `pool`, which lowers to water among stone banks, with sand on the water;
/// - the kind `tail`, whose lowerer reads an optional list of elements without asking for it first,
///   so an element that leaves the list out is refused at the read.
///
/// The component requires `fixture.gate_link`, which requires `fixture.gate_ground`, and its
/// lowerer calls a class of each.
public final class Entry implements Component {
  static final Name AT = new Name("at");
  static final Name TOP = new Name("top");
  static final Name SPAN = new Name("span");
  static final Name WAYPOINTS = new Name("waypoints");
  static final Name GRADE = new Name("grade");
  static final Name LIFT = new Name("lift");
  static final Name MODE = new Name("mode");
  static final Name OWNER = new Name("owner");
  static final Name PIERS = new Name("piers");
  static final Name ARMS = new Name("arms");
  static final Name FROM = new Name("from");
  static final Name TO = new Name("to");
  static final Name STYLE = new Name("style");
  static final Name HEIGHT = new Name("height");
  static final Name CLEARANCE = new Name("clearance");
  static final Name SLOPE = new Name("slope");
  static final Name TRIM = new Name("trim");
  static final Name BANDS = new Name("bands");
  static final Name PROFILE = new Name("profile");
  static final Name AFTER = new Name("after");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));

    registry.settings(
        new SettingsDeclaration(
            new Name("corridor"),
            List.of(
                Member.required(CLEARANCE, Member.Type.INTEGER),
                Member.optional(Member.number(SLOPE)),
                Member.optional(Member.choice(STYLE, "plain", "ribbed")),
                Member.optional(TRIM, Member.Type.RESOURCE_ID),
                Member.optional(
                    Member.records(
                        BANDS,
                        Member.required(FROM, Member.Type.INTEGER),
                        Member.required(TO, Member.Type.INTEGER),
                        Member.choice(MODE, "surface", "tunnel", "viaduct"))))));

    registry.elementKind(
        new ElementKind(
            new Name("abutment"),
            List.of(Member.required(AT, Member.Type.BOX)),
            List.of(Member.required(TOP, Member.Type.INTEGER)),
            List.of(),
            new Abutment(body)));

    registry.elementKind(
        new ElementKind(
            new Name("deck"),
            List.of(
                Member.required(SPAN, Member.Type.BOX),
                Member.optional(WAYPOINTS, Member.Type.POSITIONS),
                Member.number(GRADE),
                Member.optional(Member.number(LIFT)),
                Member.optional(Member.choice(MODE, "surface", "tunnel", "viaduct")),
                Member.optional(OWNER, Member.Type.RESOURCE_ID),
                Member.records(
                    PIERS,
                    Member.required(AT, Member.Type.INTEGER),
                    Member.required(HEIGHT, Member.Type.INTEGER),
                    Member.choice(STYLE, "plain", "ribbed")),
                Member.optional(Member.elements(ARMS)),
                Member.optional(PROFILE, Member.Type.DATA_FILE),
                Member.optional(AFTER, Member.Type.ELEMENT)),
            List.of(),
            List.of(
                new Read.OfFeature(ARMS, TOP),
                new Read.OfFacet(ARMS, body.name()),
                new Read.OfDigest(ARMS),
                new Read.OfDigest(AFTER)),
            new Deck(body)));
    registry.seamCondition(
        new SeamCondition(new Name("deck"), List.of(new Name("abutment")), List.of()));
    registry.rule(new RuleDeclaration(new Name("deck"), new Name("level"), 1, new Level()));

    registry.elementKind(
        new ElementKind(
            new Name("pool"),
            List.of(Member.required(AT, Member.Type.BOX)),
            List.of(),
            List.of(),
            new Pool(body)));

    registry.elementKind(
        new ElementKind(
            new Name("tail"),
            List.of(Member.optional(Member.elements(ARMS))),
            List.of(),
            List.of(new Read.OfFeature(ARMS, TOP)),
            new Tail()));
  }
}
