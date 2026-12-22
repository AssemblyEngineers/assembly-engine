package fixture.kits;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;

/// The component of the kit fixtures. Each of its kinds has a kit member, and builds what it builds
/// from the blocks, sections, braces and parts of the kit a design names. It names only what the
/// allow-list gives.
public final class Kits implements Component {
  private static final Name KIT = new Name("kit");
  private static final Name MODE = new Name("mode");

  @Override
  public void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("shell"), SpatialClass.BODY, Scope.UNSCOPED));
    Member kit = Member.kitFile(KIT);
    Member at = member("at", Member.Type.BOX);
    Member from = member("from", Member.Type.BOX);
    Member to = member("to", Member.Type.BOX);
    Member runs = member("runs", Member.Type.INTEGER);
    Member answer = Member.solvedDataFile(new Name("answer"));
    kind(registry, "wall", List.of(kit, from, to, runs, answer), new Wall());
    Member bend = member("bend", Member.Type.BOX);
    Member radius = member("radius", Member.Type.INTEGER);
    kind(registry, "curve", List.of(kit, from, bend, to, radius), new Curves());
    kind(registry, "truss", List.of(kit, from, to), new Trusses());
    Member side = Member.choice(new Name("side"), "north", "east", "south", "west");
    Member room = member("room", Member.Type.INTEGER);
    kind(registry, "stamp", List.of(kit, at, side, room), new Stamps());
    kind(registry, "ask", List.of(kit, at, member("mode", Member.Type.INTEGER)), new Asks());
    registry.partKind(new PartKind(new Name("peg"), List.of(kit), new Pegs()));
    registry.rule(new RuleDeclaration(new Name("ask"), new Name("named"), 1, new Named()));
    registry.report(new ReportDeclaration(new Name("ask"), new Name("named"), new Noted()));
  }

  private static Member member(String name, Member.Type type) {
    return new Member(new Name(name), type);
  }

  private static void kind(Registry registry, String name, List<Member> members, Lowerer lowerer) {
    registry.elementKind(new ElementKind(new Name(name), members, List.of(), List.of(), lowerer));
  }

  private static final class Wall implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      return Walls.forms(element);
    }
  }

  /// Reports the name of an `ask`'s kit, which shows that a rule reads it.
  private static final class Named implements Rule {
    @Override
    public List<String> check(Element element, WorldView view) {
      Kit kit = element.kit(KIT);
      return List.of("the kit " + kit.name().text());
    }
  }

  /// Writes the name of an `ask`'s kit into the plan's report. With `mode` 2 it throws once it has
  /// read the kit, which shows that a report contributor reads it.
  private static final class Noted implements ReportContributor {
    @Override
    public Report contribute(Element element, Facet planned) {
      Kit kit = element.kit(KIT);
      if (element.integer(MODE) == 2) {
        throw new AssertionError(kit.name().text());
      }
      return new Report.Str(kit.name().text());
    }
  }
}
