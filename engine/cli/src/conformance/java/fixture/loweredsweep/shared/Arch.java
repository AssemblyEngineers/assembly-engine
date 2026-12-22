package fixture.loweredsweep.shared;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// The forms of an arch: a keyed sweep on a curved path, whose rib deepens toward both ends, with
/// braces that turn and a slot along its deck. Every part touches the rib or the deck, so one leg
/// under the rib holds all of it up. The lowerer returns the forms and the solver lowers them. The
/// class ships in the engine part alone, where the component's authoring part finds it too.
public final class Arch {
  /// The role of every part of an arch, as the engine names it.
  public static final Role BODY =
      new Role(new RoleName("loweredsweep:body"), SpatialClass.BODY, Scope.UNSCOPED);

  /// The slot along the deck.
  public static final Name RAIL = new Name("rail");

  private static final Name DECK = new Name("deck");
  private static final Name RIB = new Name("rib");

  private Arch() {}

  /// The forms, which depend on no member.
  public static List<Form> forms() {
    List<Anchor> path =
        List.of(
            new Anchor.At(new Position(2, 72, 12)),
            new Anchor.At(new Position(12, 72, 12)),
            new Anchor.At(new Position(12, 72, 3)));
    List<Key> keys =
        List.of(
            key(new Rational(0, 1), -6), key(new Rational(1, 2), -2), key(new Rational(1, 1), -6));
    Part gate = gate("brace");
    var braces =
        List.of(
            new Brace(
                new Brace.End(RIB, 1, 0),
                new Brace.End(DECK, 1, 0),
                2,
                5,
                1,
                new Brace.Parts(gate, gate, gate, gate)));
    var rail = new Slot(RAIL, 0, 1, 4, Optional.of(DECK));
    return List.of(
        new Form.Sweep(
            path, List.of(0L, 5L, 0L), Path.Laying.WALKED, List.of(), List.of(rail), keys, braces));
  }

  /// A fence gate that faces east until something turns it.
  public static Part gate(String tag) {
    return Part.of(BODY, tag, new BlockState("minecraft:oak_fence_gate", Map.of("facing", "east")));
  }

  private static Key key(Rational at, long rib) {
    return new Key(
        new Place.Fraction(at),
        List.of(
            new Section(0, 0, 0, plain("deck", "minecraft:stone"), Optional.of(DECK)),
            new Section(0, rib, -1, plain("rib", "minecraft:oak_log"), Optional.of(RIB))));
  }

  private static Part plain(String tag, String block) {
    return Part.of(BODY, tag, new BlockState(block, Map.of()));
  }
}
