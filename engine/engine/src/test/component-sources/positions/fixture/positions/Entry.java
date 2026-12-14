package fixture.positions;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;

/// Registers lowerers that check the coordinates they receive.
public final class Entry implements Component {
  private static final Name POINTS = new Name("points");

  @Override
  public void register(Registry registry) {
    var members = List.of(new Member(POINTS, Member.Type.POSITIONS));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
    registry.partKind(new PartKind(new Name("fitting"), members, new Parts()));
  }

  private static void check(Element element) {
    List<Position> actual = element.positions(POINTS);
    if (actual.size() != 4) throw new IllegalStateException("wrong count");
    Position first = actual.get(0);
    Position second = actual.get(1);
    Position third = actual.get(2);
    Position fourth = actual.get(3);
    if (first.x() != 1
        || first.y() != -2
        || first.z() != 3
        || second.x() != 4
        || second.y() != 5
        || second.z() != 6
        || third.x() != 1
        || third.y() != -2
        || third.z() != 3
        || fourth.x() != 7
        || fourth.y() != 8
        || fourth.z() != 9) {
      throw new IllegalStateException("wrong positions");
    }
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      check(element);
      return List.of();
    }
  }

  private static final class Parts implements PartLowerer {
    @Override
    public Map<Position, Part> lower(Element element) {
      check(element);
      return Map.of();
    }
  }
}
