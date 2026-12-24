package fixture.brokentext.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Hands over, one way for each `mode`, a text that holds half of a surrogate pair, as a component
/// that cuts a text in the middle of an emoji does. Each element stands at the cell `at` names, one
/// above the stored ground.
public final class Entry implements Component {
  private static final String HALF = "\uD83D";
  private static final String OTHER_HALF = "\uD83C";
  private static final String PAIR = "\uD83D\uDE00";
  private static final Name MODE = new Name("mode");
  private static final Name AT = new Name("at");
  private static final Name SHOWS = new Name("shows");

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    var members =
        List.of(new Member(MODE, Member.Type.INTEGER), new Member(AT, Member.Type.INTEGER));
    var lowerer = new Posts(body);

    Name post = new Name("post");
    registry.elementKind(new ElementKind(post, members, List.of(), List.of(), lowerer));
    var features = List.of(new Member(SHOWS, Member.Type.RESOURCE_ID));
    registry.elementKind(
        new ElementKind(new Name("sign"), members, features, List.of(), new Signs(body)));
    Name ruled = new Name("ruled");
    var plain = new Plain(body);
    registry.elementKind(new ElementKind(ruled, members, List.of(), List.of(), plain));
    registry.rule(new RuleDeclaration(ruled, new Name("check"), 1, new Texts()));
    Name placed = new Name("placed");
    registry.elementKind(new ElementKind(placed, members, List.of(), List.of(), plain));
    registry.rule(new RuleDeclaration(placed, new Name("probe"), 1, new Problems()));
    Name told = new Name("told");
    registry.elementKind(new ElementKind(told, members, List.of(), List.of(), new Spanned(plain)));
    registry.report(new ReportDeclaration(told, new Name("note"), new Notes()));
    var solved =
        List.of(
            new Member(MODE, Member.Type.INTEGER),
            new Member(AT, Member.Type.INTEGER),
            Member.solvedDataFile(new Name("answer")));
    registry.elementKind(new ElementKind(new Name("answer"), solved, List.of(), List.of(), plain));
  }

  private static Position position(Element element) {
    long at = element.integer(AT);
    return new Position(at % 16, 64, at / 16);
  }

  private static Box cell(Position at) {
    return new Box(at, at);
  }

  private static BlockState stone() {
    return new BlockState("minecraft:stone", Map.of());
  }

  /// A block of stone, for the kinds whose texts come from somewhere else than their lowerer.
  private static final class Plain implements Lowerer {
    private final Role body;

    Plain(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) {
      return List.of(new Form.Solid(cell(position(element)), Part.of(body, "plain", stone())));
    }
  }

  /// The forms of a `post`, whose lowerer is where the element's `mode` puts the broken text.
  private static final class Posts implements Lowerer {
    private final Role body;

    Posts(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      int mode = (int) element.integer(MODE);
      Position at = position(element);
      Part part = Part.of(body, "post", stone());
      var forms = new ArrayList<Form>();
      forms.add(new Form.Solid(cell(at), part));
      List<String> cut = List.of("minecraft:" + HALF);
      switch (mode) {
        case 1 -> throw new LoweringRefusal("cut " + PAIR + " off " + HALF);
        case 2 -> spans(forms, part, at);
        case 3 -> forms.add(new Form.Span(cell(new Position(at.x(), 70, at.z())), "gap " + HALF));
        case 4 -> forms.add(new Form.Solid(cell(at), Part.of(body, HALF, stone())));
        case 5 -> forms.add(new Form.Removal(cell(at), cut));
        case 6 -> forms.add(new Form.GuardedSolid(cell(at), part, cut));
        case 7 -> forms.add(new Form.Columns(cell(at), part, cut));
        case 8 -> forms.add(new Form.Mark(new Name("foot"), ground(at, cut)));
        case 9 ->
            forms.add(new Form.Stamp(ground(at, cut), 0, Map.of(new Position(0, 0, 0), part)));
        case 10 ->
            forms.add(
                new Form.Sweep(
                    List.of(new Anchor.At(at), ground(new Position(at.x(), 64, at.z() + 1), cut)),
                    List.of(new Section(0, 0, part))));
        case 11 -> forms.add(solid(at, new BlockState("minecraft:" + HALF, Map.of())));
        case 12 -> forms.add(solid(at, new BlockState("minecraft:stone", Map.of("lit", HALF))));
        case 13 ->
            forms.add(
                new Form.Solid(
                    cell(at), Part.withPayload(body, "post", stone(), "{a:\"" + HALF + "\"}")));
        case 99 -> throw new IllegalStateException("broke " + HALF);
        default -> {}
      }
      return forms;
    }

    private Form solid(Position at, BlockState block) {
      return new Form.Solid(cell(at), Part.of(body, "post", block));
    }

    private static Anchor ground(Position from, List<String> passes) {
      return new Anchor.GroundBelow(new Anchor.At(from), passes);
    }

    /// Two spans whose labels differ only in the half they hold, so they are one label once the
    /// Engine has taken them over.
    private static void spans(List<Form> forms, Part part, Position at) {
      Position above = new Position(at.x(), 65, at.z());
      forms.add(new Form.Solid(cell(above), part));
      forms.add(new Form.Span(cell(at), "deck " + HALF));
      forms.add(new Form.Span(cell(above), "deck " + OTHER_HALF));
    }
  }

  /// Publishes a resource id, a broken one in mode 1.
  private static final class Signs implements Lowerer {
    private final Role body;

    Signs(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) {
      String shows = element.integer(MODE) == 1 ? "minecraft:" + HALF : "minecraft:stone";
      return List.of(
          new Form.Solid(cell(position(element)), Part.of(body, "sign", stone())),
          new Form.Feature(SHOWS, new Value.OfResourceId(shows)));
    }
  }

  /// A rule that gives a text.
  private static final class Texts implements Rule {
    @Override
    public List<String> check(Element element, WorldView view) {
      return List.of("too tall " + HALF);
    }
  }

  /// A rule that gives a problem about the element's cell.
  private static final class Problems implements PositionedRule {
    @Override
    public List<Problem> problems(Element element, WorldView view) {
      return List.of(new Problem("leaks " + HALF, List.of(position(element))));
    }
  }

  /// The plain block and, in mode 1, a span that holds none of its cells, which an element with a
  /// broken report has no finding for.
  private static final class Spanned implements Lowerer {
    private final Lowerer plain;

    Spanned(Lowerer plain) {
      this.plain = plain;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      var forms = new ArrayList<Form>();
      for (Form form : plain.lower(element)) forms.add(form);
      if (element.integer(MODE) == 1) {
        Position at = position(element);
        forms.add(new Form.Span(cell(new Position(at.x(), 70, at.z())), "unjudged"));
      }
      return forms;
    }
  }

  /// A report with a broken string in mode 1, a broken key in mode 2 and a broken string below an
  /// array in mode 3.
  private static final class Notes implements ReportContributor {
    @Override
    public Report contribute(Element element, Facet planned) {
      // A switch expression over these would name their common class, `Record`, in the stack map,
      // which no component may name.
      int mode = (int) element.integer(MODE);
      if (mode == 1) return new Report.Obj(Map.of("note", new Report.Str("cut " + HALF)));
      if (mode == 2) return new Report.Obj(Map.of("cut " + HALF, new Report.Int(1)));
      if (mode == 3) return new Report.Arr(List.of(new Report.Str(HALF)));
      return new Report.Str("whole " + PAIR);
    }
  }
}
