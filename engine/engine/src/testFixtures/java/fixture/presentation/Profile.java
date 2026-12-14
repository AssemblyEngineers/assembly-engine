package fixture.presentation;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Sets one stone at the row origin raised by each scalar, read through the fallback accessors, so
/// an unset member lowers as the default it declares.
final class Profile implements Lowerer {
  private final Role role;

  Profile(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    RecordValue row = element.record(Entry.ROWS.name(), 0);
    Position origin = row.box(Entry.AREA.name()).min();
    long y =
        origin.y()
            + element.integerOrDefault(Entry.HEIGHT)
            + element.numberOrDefault(Entry.GRADE).floor()
            + element.choiceOrDefault(Entry.MODE)
            + row.integerOrDefault(Entry.RISE)
            + row.numberOrDefault(Entry.SLOPE).floor()
            + row.choiceOrDefault(Entry.EDGE);

    var position = new Position(origin.x(), y, origin.z());
    var stone = Part.of(role, "profile", new BlockState("minecraft:stone", Map.of()));
    return List.of(new Form.Cells(Map.of(position, stone)));
  }
}
