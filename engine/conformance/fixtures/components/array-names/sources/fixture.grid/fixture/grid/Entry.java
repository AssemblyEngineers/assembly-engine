package fixture.grid;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    int[][] grid = new int[2][3];
    int[] row = grid[1].clone();
    registry.elementKind(new ElementKind(new Name("grid_" + row.length)));
  }
}
