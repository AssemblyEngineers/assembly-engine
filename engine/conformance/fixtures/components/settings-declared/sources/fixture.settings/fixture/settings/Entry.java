package fixture.settings;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;

/// A component built against level 0.5.9 that declares the group of settings `transport`, with a
/// required integer, an optional number, an optional choice and an optional resource id. Its
/// element kinds read the group from a lowerer, a rule and a report contributor:
///
/// - `route` lowers to a row of cells as wide as `min_radius`, at a height the grade gives and of a
///   block the mode gives, publishes the radius, has a rule that finds a radius over 12 too wide
///   and a contributor that reports the radius;
/// - `lazy` reads `min_radius` in its lowerer, catches the exception when the site wrote no block,
///   and gives its forms all the same;
/// - `dependent` reads the radius `route` publishes;
/// - `ruled` and `reported` set one cell and read `min_radius` in a rule and a contributor, and let
///   the exception of the read leave it when the site wrote no block;
/// - `aborting` has a rule that reads `min_radius`, catches the exception of that read and then
///   throws another.
public final class Entry implements Component {
  static final Name RADIUS = new Name("min_radius");
  static final Name GRADE = new Name("max_grade_percent");
  static final Name MODE = new Name("mode");
  static final Name CLASS = new Name("class");
  static final Name X = new Name("x");
  static final Name ON = new Name("on");
  static final Name PUBLISHED = new Name("radius");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.settings(
        new SettingsDeclaration(
            new Name("transport"),
            List.of(
                Member.required(RADIUS, Member.Type.INTEGER),
                Member.optional(Member.number(GRADE)),
                Member.optional(Member.choice(MODE, "surface", "tunnel", "viaduct")),
                Member.optional(CLASS, Member.Type.RESOURCE_ID))));

    List<Member> at = List.of(Member.required(X, Member.Type.INTEGER));
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            at,
            List.of(Member.required(PUBLISHED, Member.Type.INTEGER)),
            List.of(),
            new Row(body)));
    kind(registry, "lazy", at, new Lazy(body));
    kind(registry, "ruled", at, new Single(body));
    kind(registry, "reported", at, new Single(body));
    kind(registry, "aborting", at, new Single(body));
    registry.elementKind(
        new ElementKind(
            new Name("dependent"),
            List.of(
                Member.required(X, Member.Type.INTEGER), Member.required(ON, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfFeature(ON, PUBLISHED)),
            new Follow(body)));

    registry.rule(new RuleDeclaration(new Name("route"), new Name("wide"), 1, new Wide()));
    registry.rule(new RuleDeclaration(new Name("ruled"), new Name("needs"), 1, new Needs()));
    registry.rule(
        new RuleDeclaration(new Name("aborting"), new Name("swallows"), 1, new Swallows()));
    registry.report(new ReportDeclaration(new Name("route"), new Name("radius"), new Radius()));
    registry.report(new ReportDeclaration(new Name("reported"), new Name("needs"), new Wanted()));
  }

  private static void kind(Registry registry, String name, List<Member> members, Lowerer lowerer) {
    registry.elementKind(new ElementKind(new Name(name), members, List.of(), List.of(), lowerer));
  }
}
