package fixture.named.engine;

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
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;

/// Registers kinds that name each other. A `tunnel` is solved and may name what it carries, and a
/// `fork` is solved and names nothing. A `fit` is solved and reads the digest of the element it
/// fits, so it is solved after it. A `road` names lists of elements. A `lining` fits `main` unless
/// it says otherwise. A `seam` names an element in a record only, and the `fits` of a `tag` is a
/// word that names no element.
///
/// A solved element and a road set one stone at the first cell of their box.
public final class Entry implements Component {
  private static final Name AT = new Name("at");
  private static final Name ANSWER = new Name("answer");
  private static final Name FITS = new Name("fits");
  private static final Member PLACE = new Member(AT, Member.Type.BOX);

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    var fits = Member.optional(FITS, Member.Type.ELEMENT);
    var fitted = Member.optional(Member.elements(FITS));
    var answer = Member.solvedDataFile(ANSWER);

    var carries = Member.optional(new Name("carries"), Member.Type.ELEMENT);
    registry.elementKind(
        new ElementKind(
            new Name("tunnel"),
            List.of(PLACE, carries, answer),
            List.of(),
            List.of(),
            new Solved(body)));
    registry.elementKind(
        new ElementKind(
            new Name("fork"), List.of(PLACE, answer), List.of(), List.of(), new Solved(body)));
    registry.elementKind(
        new ElementKind(
            new Name("pad"), List.of(PLACE, answer), List.of(), List.of(), new Solved(body)));
    registry.elementKind(
        new ElementKind(
            new Name("fit"),
            List.of(PLACE, fits, answer),
            List.of(),
            List.of(new Read.OfDigest(FITS)),
            new Solved(body)));
    registry.elementKind(
        new ElementKind(
            new Name("road"),
            List.of(PLACE, fitted, Member.optional(Member.elements(new Name("on")))),
            List.of(),
            List.of(),
            new Stone(body)));

    var byDefault =
        new MemberPresentation.Declaration(
            fits, MemberPresentation.builder().defaultElement(new Name("main")).build(), List.of());
    registry.elementKind(
        ElementKind.dataOnly(new Name("lining"), List.of(PLACE, fits))
            .withPresentation(new MemberPresentation.Kind(List.of(byDefault), List.of())));
    var seam =
        Member.optional(Member.records(FITS, new Member(new Name("of"), Member.Type.ELEMENT)));
    registry.elementKind(ElementKind.dataOnly(new Name("seam"), List.of(PLACE, seam)));
    var word = Member.optional(Member.openName(FITS, new Name("part")));
    registry.elementKind(ElementKind.dataOnly(new Name("tag"), List.of(PLACE, word)));
  }

  /// One stone at the first cell of an element's box.
  private static List<Form> stone(Role body, Element element) {
    var first = element.box(AT).min();
    var block = new BlockState("minecraft:stone", Map.of());
    return List.of(new Form.Solid(new Box(first, first), Part.of(body, "cell", block)));
  }

  /// Sets its stone without a solve.
  private static final class Stone implements Lowerer {
    private final Role body;

    Stone(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) {
      return stone(body, element);
    }
  }

  /// Waits for a solve of the element as it now is, whose payload starts with its digest.
  private static final class Solved implements Lowerer {
    private final Role body;

    Solved(Role body) {
      this.body = body;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
      var answer = element.dataFile(ANSWER);
      var digest = element.digest();
      for (int i = 0; i < digest.remaining(); i++) {
        if (answer.get(i) != digest.get(i)) throw new LoweringRefusal("stale_solution");
      }
      return stone(body, element);
    }
  }
}
