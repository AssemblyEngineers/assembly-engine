package fixture.positioned;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Position;

/// The rules of the component, by mode. Each returns the same problems for every element and reads
/// nothing, so the cells it names are the ones the fixtures state, in or out of the rule's margin.
final class Problems implements PositionedRule {
  /// Five problems: one text with a cell two steps past the margin of a box from [4, 0, 3] to [6,
  /// 0, 3], one with three listed cells and a repeat, one whose cells are a prefix of those, and
  /// one text twice, with no cell and with one.
  static final int GROUNDED = 0;

  /// Two problems of one text, the first with 18 cells and the second with 17, whose first 16 are
  /// the same.
  static final int CROWDED = 1;

  private final int mode;

  Problems(int mode) {
    this.mode = mode;
  }

  @Override
  public List<Problem> problems(Element element, WorldView view) {
    if (mode == CROWDED) {
      return List.of(
          new Problem("too many cells", row(18)), new Problem("too many cells", row(17)));
    }
    String under = "nothing under the cell";
    return List.of(
        new Problem(under, List.of(new Position(9, 0, 3))),
        new Problem(
            under,
            List.of(
                new Position(7, 0, 4),
                new Position(7, 0, 3),
                new Position(7, 0, 4),
                new Position(6, 0, 3))),
        new Problem(under, List.of(new Position(7, 0, 3), new Position(6, 0, 3))),
        new Problem("no support", List.of()),
        new Problem("no support", List.of(new Position(6, 0, 3))));
  }

  // The first `count` cells of the rows z = 0 and z = 1, nine to a row, in ascending order.
  private static List<Position> row(int count) {
    Position[] cells = new Position[count];
    for (int i = 0; i < count; i++) {
      cells[i] = new Position(i % 9, 0, i / 9);
    }
    return List.of(cells);
  }
}
