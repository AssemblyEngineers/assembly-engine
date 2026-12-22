package fixture.fallback.engine;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Registers the kinds of the default element and data file fixtures. A `post` stands as high as
/// its `style` says, one higher when the first section of its `kit` is `tall`, in the block its
/// `notes` choose. All three have defaults, so a design can leave each of them out. A `pair` has
/// two members that share one default element, and a `ring` reads through a member whose default is
/// the ring named `loop`. A `style` also has a `width` and a `finish` file, both with defaults. The
/// kinds of [Placed] are registered beside these.
///
/// A solved file of a `style` or a `post` starts with the digests its solver read, and lowering
/// refuses it as stale when any differs from the element's now.
public final class Entry implements Component {
  static final Member STYLE = Member.optional(new Name("style"), Member.Type.ELEMENT);
  static final Member KIT = Member.optional(Member.kitFile(new Name("kit")));
  static final Member NOTES = Member.optional(new Name("notes"), Member.Type.DATA_FILE);

  private static final Member HEIGHT = new Member(new Name("height"), Member.Type.INTEGER);
  private static final Name AT = new Name("at");
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("shell"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(style());
    registry.elementKind(pair());
    registry.elementKind(ring());
    Placed.register(registry);

    var members =
        List.of(new Member(AT, Member.Type.BOX), STYLE, KIT, NOTES, Member.solvedDataFile(ANSWER));
    var reads =
        List.<Read>of(
            new Read.OfDigest(STYLE.name()), new Read.OfFeature(STYLE.name(), HEIGHT.name()));
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                declared(
                    STYLE,
                    MemberPresentation.builder().defaultElement(new Name("plain_style")).build()),
                declared(
                    KIT,
                    MemberPresentation.builder()
                        .defaultDataFile("fixture.fallback:kits/plain.aekit")
                        .build()),
                declared(
                    NOTES,
                    MemberPresentation.builder()
                        .defaultDataFile("fixture.fallback:notes/plain.txt")
                        .build())),
            List.of());
    registry.elementKind(
        new ElementKind(new Name("post"), members, List.of(), reads, new Post(), presentation));
  }

  private static ElementKind style() {
    var width = Member.optional(new Name("width"), Member.Type.INTEGER);
    var finish = Member.optional(new Name("finish"), Member.Type.DATA_FILE);
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                declared(width, MemberPresentation.builder().defaultValue(1).build()),
                declared(
                    finish,
                    MemberPresentation.builder()
                        .defaultDataFile("fixture.fallback:finishes/plain.txt")
                        .build())),
            List.of());
    return new ElementKind(
        new Name("style"),
        List.of(HEIGHT, width, finish, Member.solvedDataFile(ANSWER)),
        List.of(HEIGHT),
        List.of(),
        new Style(),
        presentation);
  }

  private static ElementKind pair() {
    var left = Member.optional(new Name("left"), Member.Type.ELEMENT);
    var right = Member.optional(new Name("right"), Member.Type.ELEMENT);
    var plain = MemberPresentation.builder().defaultElement(new Name("plain_style")).build();
    return ElementKind.dataOnly(new Name("pair"), List.of(left, right))
        .withPresentation(
            new MemberPresentation.Kind(
                List.of(declared(left, plain), declared(right, plain)), List.of()));
  }

  /// A kind that publishes the height it reads through `next`, which a design can leave out.
  private static ElementKind ring() {
    Member next = Ring.NEXT;
    var loop = MemberPresentation.builder().defaultElement(new Name("loop")).build();
    return new ElementKind(
        new Name("ring"),
        List.of(next),
        List.of(HEIGHT),
        List.of(new Read.OfFeature(next.name(), HEIGHT.name())),
        new Ring(),
        new MemberPresentation.Kind(List.of(declared(next, loop)), List.of()));
  }

  /// Refuses a solved file whose digest at one place is not the digest given.
  private static void current(ByteBuffer answer, int place, ByteBuffer digest)
      throws LoweringRefusal {
    for (int i = 0; i < 32; i++) {
      if (answer.get(place * 32 + i) != digest.get(i)) {
        throw new LoweringRefusal("stale_solution");
      }
    }
  }

  private static MemberPresentation.Declaration declared(Member member, MemberPresentation facts) {
    return new MemberPresentation.Declaration(member, facts, List.of());
  }

  /// Publishes the height the ring it names publishes.
  private static final class Ring implements Lowerer {
    static final Member NEXT = Member.optional(new Name("next"), Member.Type.ELEMENT);

    @Override
    public List<Form> lower(Element element) {
      Value height = element.feature(NEXT.name(), HEIGHT.name());
      return List.of(new Form.Feature(HEIGHT.name(), height));
    }
  }

  /// Publishes its height and sets no cells.
  private static final class Style implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (element.has(ANSWER)) {
        current(element.dataFile(ANSWER), 0, element.digest());
      }
      long height = element.integer(HEIGHT.name());
      return List.of(new Form.Feature(HEIGHT.name(), new Value.OfInteger(height)));
    }
  }

  /// Stands the post. Every part of it comes through a member a design can leave out.
  private static final class Post implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (element.has(ANSWER)) {
        ByteBuffer answer = element.dataFile(ANSWER);
        current(answer, 0, element.digest());
        current(answer, 1, element.digestOf(STYLE.name()));
        current(answer, 2, element.dataFileDigest(KIT.name()));
        current(answer, 3, element.dataFileDigest(NOTES.name()));
      }
      Name style = element.elementOrDefault(STYLE);
      var height = (Value.OfInteger) element.feature(STYLE.name(), HEIGHT.name());
      ByteBuffer notes = element.dataFileOrDefault(NOTES);
      Kit kit = element.kitOrDefault(KIT);

      String block = notes.get(0) == 'd' ? "minecraft:dirt" : "minecraft:stone";
      long extra = kit.sections().get(0).equals(new Name("tall")) ? 1 : 0;
      Position foot = element.box(AT).min();
      var top = new Position(foot.x(), foot.y() + height.integer() + extra - 1, foot.z());
      var role = new Role(new RoleName("fallback:shell"), SpatialClass.BODY, Scope.UNSCOPED);
      Part part = Part.of(role, style.text(), new BlockState(block, Map.of()));
      return List.of(new Form.Solid(new Box(foot, top), part));
    }
  }
}
