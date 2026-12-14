package fixture.rules;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import java.util.List;

/// The rules of the component, by mode. Each looks along x from the east end of the element's `at`
/// box at the height and depth of its lowest corner. A block is held as an `Object` and compared
/// with `Object.equals`, since the allow-list gives a component no member of `String`.
final class Check implements Rule {
  /// Fails when the cell one step east of the box holds stone.
  static final int EAST = 0;

  /// Fails twice, with its texts out of order, when the cell three steps east of the box holds
  /// stone.
  static final int FAR = 1;

  /// Always throws.
  static final int BOOM = 2;

  /// Reads the cell two steps east of the box, past a margin of 1.
  static final int OUTSIDE = 3;

  /// Fails once with the number of calls of this mode in the load so far, this one included.
  static final int COUNT = 4;

  /// The calls of `COUNT` so far. A component's class loader is one load's, so a plan starts at 0.
  private static int calls;

  private final int mode;

  Check(int mode) {
    this.mode = mode;
  }

  @Override
  public List<String> check(Element element, WorldView view) {
    if (mode == BOOM) {
      throw new IllegalStateException("the rule boom failed");
    }
    if (mode == COUNT) {
      calls = calls + 1;
      return List.of("call " + calls);
    }
    Box box = element.box(Kind.AT);
    int x = (int) box.max().x();
    int y = (int) box.min().y();
    int z = (int) box.min().z();
    if (mode == EAST) {
      Object block = view.block(x + 1, y, z);
      return block.equals("minecraft:stone") ? List.of("stone to the east") : List.of();
    }
    if (mode == FAR) {
      Object block = view.block(x + 3, y, z);
      return block.equals("minecraft:stone")
          ? List.of("stone three cells east", "also: stone three cells east")
          : List.of();
    }
    // A `String` joins by `+` through the allow-listed `StringConcatFactory` alone; an `Object`
    // would also name `String.valueOf`.
    String block = view.block(x + 2, y, z);
    return List.of("read " + block + " past the margin");
  }
}
