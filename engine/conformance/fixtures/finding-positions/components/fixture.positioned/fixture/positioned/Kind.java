package fixture.positioned;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;

/// The lowerer of every element kind of the component, chosen by its mode.
final class Kind implements Lowerer {
  static final Name AT = new Name("at");
  static final Name START = new Name("start");
  static final Name END = new Name("end");

  /// Stone in the element's `at` box.
  static final int SOLID = 0;

  /// Refuses with a message.
  static final int REASONED = 1;

  /// Refuses with no message.
  static final int BARE = 2;

  /// Refuses with an empty message.
  static final int EMPTY = 3;

  /// Gives a mark at the mark `end` of the element `lintel`, which that element refused to give.
  static final int RAIL = 4;

  /// A rail of stone from the lowest corner of `start` to that of `end`, with the slot `posts` on
  /// it.
  static final int TRACK = 5;

  private final Role role;
  private final int mode;

  Kind(Role role, int mode) {
    this.role = role;
    this.mode = mode;
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (mode == REASONED) {
      throw new LoweringRefusal("span must be at least 2 cells");
    }
    if (mode == BARE) {
      throw new LoweringRefusal();
    }
    if (mode == EMPTY) {
      throw new LoweringRefusal("");
    }
    if (mode == RAIL) {
      return List.of(new Form.Mark(new Name("here"), new Anchor.Named(new Name("lintel"), END)));
    }
    if (mode == TRACK) {
      Part rail = Part.of(role, "rail", new BlockState("minecraft:stone", Map.of()));
      return List.of(
          new Form.Sweep(
              List.of(
                  new Anchor.At(element.box(START).min()), new Anchor.At(element.box(END).min())),
              List.of(new Section(0, 0, rail)),
              List.of(new Slot(new Name("posts"), 0, 0, 1))));
    }
    Part part = Part.of(role, "fixture", new BlockState("minecraft:stone", Map.of()));
    return List.of(new Form.Solid(element.box(AT), part));
  }
}
