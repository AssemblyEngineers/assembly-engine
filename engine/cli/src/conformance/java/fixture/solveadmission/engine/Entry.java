package fixture.solveadmission.engine;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.FinishedRuleDeclaration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SeamCondition;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// Registers a solved member and distinct named-input and failure-propagation edges.
public final class Entry implements Component, Lowerer, Rule {
  @Override
  public void register(Registry registry) {
    Name digest = new Name("digest");
    Name omitted = new Name("omitted");
    registry.role(new RoleDeclaration(new Name("deck"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            members(digest, omitted),
            List.of(),
            List.of(new Read.OfDigest(digest), new Read.OfDigest(omitted)),
            this));
    conditioned(registry, digest, omitted);
    judged(registry, digest, omitted);
  }

  /// The kind whose elements a rule faults.
  private void judged(Registry registry, Name digest, Name omitted) {
    var reads = List.<Read>of(new Read.OfDigest(digest), new Read.OfDigest(omitted));
    Name kind = new Name("judged");
    registry.elementKind(new ElementKind(kind, members(digest, omitted), List.of(), reads, this));
    registry.rule(new RuleDeclaration(kind, new Name("sound"), 1, this));
    Name finished = new Name("finished");
    registry.elementKind(
        new ElementKind(finished, members(digest, omitted), List.of(), reads, this));
    registry.finishedRule(new FinishedRuleDeclaration(finished, new Name("clear"), 64, this));
  }

  @Override
  public List<String> check(Element element, WorldView view) {
    return List.of("the " + element.name().text() + " is unsound");
  }

  private static List<Member> members(Name digest, Name omitted) {
    return List.of(
        new Member(new Name("mode"), Member.Type.INTEGER),
        Member.solvedDataFile(new Name("answer")),
        Member.optional(Member.elements(new Name("inputs"))),
        Member.optional(new Name("input"), Member.Type.ELEMENT),
        Member.optional(Member.elements(digest)),
        Member.optional(omitted, Member.Type.ELEMENT),
        Member.optional(Member.openName(new Name("label"), new Name("tag"))));
  }

  /// The kinds whose elements a condition judges: a seam that wants stone and cells that want sand
  /// below them.
  private void conditioned(Registry registry, Name digest, Name omitted) {
    var reads = List.<Read>of(new Read.OfDigest(digest), new Read.OfDigest(omitted));
    for (String kind : List.of("portal", "ledge")) {
      registry.elementKind(
          new ElementKind(new Name(kind), members(digest, omitted), List.of(), reads, this));
    }

    var deck = new Role(new RoleName("solveadmission:deck"), SpatialClass.BODY, Scope.UNSCOPED);
    registry.seamCondition(
        new SeamCondition(new Name("portal"), List.of(), List.of("minecraft:stone")));
    registry.supportCondition(
        new SupportCondition(
            new Name("ledge"),
            deck,
            Side.DOWN,
            List.of("minecraft:sand"),
            SupportCondition.SturdyFace.DOES_NOT_MEET));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    int mode = (int) element.integer(new Name("mode"));
    if (mode == 1) throw new LoweringRefusal("stale_solution");
    if (mode == 2) throw new LoweringRefusal("re-solve " + element.name().text());
    if (mode == 3) throw new LoweringRefusal("re-solve " + element.name().text() + " first");
    if (mode == 4) throw new LoweringRefusal("re-solve other");
    if (mode == 5) throw new LoweringRefusal("some other problem");
    if (mode == 6) element.digestOf(new Name("omitted"));
    if (mode == 7) throw new LoweringRefusal("stale_solution later");
    // On the floor of the site, where a block does not float.
    var at = new Position(4, 0, 4);
    var span = new Form.Span(new Box(at, at), "the deck");
    if (mode == 8) {
      return List.of(new Form.Solid(new Box(at, at), deck("minecraft:stone")), span);
    }
    if (mode == 9) return List.of(span);
    if (mode == 10) {
      var beside = new Position(5, 0, 4);
      return List.of(
          new Form.Solid(new Box(beside, beside), deck("minecraft:stone")),
          new Form.Carrier(new Name("deck"), new Box(at, at)));
    }
    if (mode == 11) {
      var beside = new Position(5, 0, 4);
      return List.of(new Form.Solid(new Box(beside, beside), deck("minecraft:air")));
    }
    return physical(mode);
  }

  /// The cell a physical state sets, over the blocks of its own snapshot, and none for the others.
  private static List<Form> physical(int mode) {
    return switch (mode) {
      case 12 -> cell(5, 1, 5, "minecraft:air");
      case 13 -> cell(2, 2, 1, "minecraft:sand");
      case 14 -> cell(7, 1, 7, "minecraft:oak_leaves");
      case 15 -> cell(2, 1, 7, "minecraft:air");
      case 16 -> cell(8, 0, 2, "minecraft:oak_log");
      case 17 -> gap();
      case 18 -> cell(7, 1, 3, "minecraft:stone");
      case 19 -> cell(6, 1, 1, "minecraft:nonsuch");
      case 20 -> cell(0, 1, 5, "minecraft:cobblestone_wall");
      case 21 -> cell(4, 1, 7, "minecraft:stone");
      case 22 -> cell(4, 1, 6, "minecraft:stone");
      default -> List.of();
    };
  }

  /// A cell with a seam that faces an empty cell.
  private static List<Form> gap() {
    var at = new Position(3, 1, 3);
    return List.of(
        new Form.Solid(new Box(at, at), deck("minecraft:stone")), new Form.Terminal(at, Side.EAST));
  }

  private static List<Form> cell(int x, int y, int z, String block) {
    var at = new Position(x, y, z);
    return List.of(new Form.Solid(new Box(at, at), deck(block)));
  }

  private static Part deck(String block) {
    var role = new Role(new RoleName("solveadmission:deck"), SpatialClass.BODY, Scope.UNSCOPED);
    return Part.of(role, "deck", new BlockState(block, Map.of()));
  }
}
