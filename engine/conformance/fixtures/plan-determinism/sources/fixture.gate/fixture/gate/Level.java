package fixture.gate;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The rule `level` of `deck`: a deck whose grade rounds to more than three times the clearance of
/// the settings is too steep, and so is one whose far end has no stone beyond it. Each problem
/// names the cells it is about.
final class Level implements PositionedRule {
  @Override
  public List<Problem> problems(Element element, WorldView view) {
    Box span = element.box(Entry.SPAN);
    long limit = element.setting(Entry.CLEARANCE).integer() * 3;
    Position start = span.min();
    List<Problem> found = new ArrayList<>();
    if (element.number(Entry.GRADE).round() > limit) {
      found.add(
          new Problem(
              "the grade is steeper than the clearance allows", List.of(start, span.max())));
    }
    Position end = span.max();
    String beyond = view.block((int) end.x() + 1, (int) end.y(), (int) end.z());
    if (!beyond.equals("minecraft:stone")) {
      found.add(new Problem("the far end has no abutment", List.of(end)));
    }
    return found;
  }
}
