package fixture.fallback.engine;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The kinds for what a default does beyond one element's own lowering. A `pier` is always refused
/// and can carry a `deck`, which has a span nothing else carries. A `chair` is a part for the slot
/// of a `rail`, in a block its default style chooses. A `gate` has two kit members that share one
/// default kit.
final class Placed {
  private Placed() {}

  static void register(Registry registry) {
    registry.elementKind(
        new ElementKind(new Name("deck"), List.of(Deck.AT), List.of(), List.of(), new Deck()));
    registry.elementKind(pier());
    registry.elementKind(
        new ElementKind(new Name("rail"), List.of(), List.of(), List.of(), new Rail()));
    registry.partKind(
        new PartKind(new Name("chair"), List.of(Entry.STYLE), new Chair())
            .withPresentation(
                presentation(
                    Entry.STYLE,
                    MemberPresentation.builder().defaultElement(new Name("plain_style")).build())));
    registry.elementKind(gate());
  }

  private static ElementKind pier() {
    var carries = Member.optional(new Name("carries"), Member.Type.ELEMENT);
    var deck = MemberPresentation.builder().defaultElement(new Name("main_deck")).build();
    return new ElementKind(
        new Name("pier"),
        List.of(carries),
        List.of(),
        List.of(),
        new Pier(),
        presentation(carries, deck));
  }

  private static ElementKind gate() {
    var front = Member.optional(Member.kitFile(new Name("front")));
    var back = Member.optional(Member.kitFile(new Name("back")));
    var plain =
        MemberPresentation.builder().defaultDataFile("fixture.fallback:kits/plain.aekit").build();
    return ElementKind.dataOnly(new Name("gate"), List.of(front, back))
        .withPresentation(
            new MemberPresentation.Kind(
                List.of(
                    new MemberPresentation.Declaration(front, plain, List.of()),
                    new MemberPresentation.Declaration(back, plain, List.of())),
                List.of()));
  }

  private static MemberPresentation.Kind presentation(Member member, MemberPresentation facts) {
    return new MemberPresentation.Kind(
        List.of(new MemberPresentation.Declaration(member, facts, List.of())), List.of());
  }

  private static Part part(String block) {
    var role = new Role(new RoleName("fallback:shell"), SpatialClass.BODY, Scope.UNSCOPED);
    return Part.of(role, "placed", new BlockState(block, Map.of()));
  }

  /// A row of cells, all of which is a span.
  private static final class Deck implements Lowerer {
    static final Member AT = new Member(new Name("at"), Member.Type.BOX);

    @Override
    public List<Form> lower(Element element) {
      Box at = element.box(AT.name());
      return List.of(new Form.Solid(at, part("minecraft:stone")), new Form.Span(at, "the deck"));
    }
  }

  /// Refuses every element.
  private static final class Pier implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      throw new LoweringRefusal();
    }
  }

  /// A straight run with a slot above it at both ends.
  private static final class Rail implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      List<Anchor> path =
          List.of(new Anchor.At(new Position(2, 0, 8)), new Anchor.At(new Position(6, 0, 8)));
      return List.of(
          new Form.Sweep(
              path,
              List.of(new Section(0, 0, part("minecraft:stone"))),
              List.of(new Slot(new Name("seat"), 0, 1, 4))));
    }
  }

  /// One block at each point of the slot.
  private static final class Chair implements PartLowerer {
    @Override
    public Map<Position, Part> lower(Element element) {
      boolean plain = element.elementOrDefault(Entry.STYLE).text().equals("plain_style");
      return Map.of(new Position(0, 0, 0), part(plain ? "minecraft:oak_log" : "minecraft:dirt"));
    }
  }
}
