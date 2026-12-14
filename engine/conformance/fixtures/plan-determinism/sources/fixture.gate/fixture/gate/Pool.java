package fixture.gate;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The lowerer of `pool`: water at the lowest corner of its box, stone banks on its four sides at
/// the same height, and sand on the water. The sand is a falling block over a liquid, so the plan
/// writes the water before the sand it holds back, and the pool gets a finding of falling.
final class Pool implements Lowerer {
  private final Role role;

  Pool(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) {
    Position centre = element.box(Entry.AT).min();
    Part water = Part.of(role, "water", new BlockState("minecraft:water", Map.of("level", "0")));
    Part bank = Part.of(role, "bank", new BlockState("minecraft:stone", Map.of()));
    Part sand = Part.of(role, "dune", new BlockState("minecraft:sand", Map.of()));

    TreeMap<Position, Part> cells = new TreeMap<>();
    cells.put(centre, water);
    cells.put(new Position(centre.x() + 1, centre.y(), centre.z()), bank);
    cells.put(new Position(centre.x(), centre.y(), centre.z() + 1), bank);
    cells.put(new Position(centre.x(), centre.y(), centre.z() - 1), bank);
    cells.put(new Position(centre.x() - 1, centre.y(), centre.z()), bank);
    cells.put(new Position(centre.x(), centre.y() + 1, centre.z()), sand);
    return List.of(new Form.Cells(cells));
  }
}
