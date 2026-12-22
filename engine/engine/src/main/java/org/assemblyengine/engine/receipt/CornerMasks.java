package org.assemblyengine.engine.receipt;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Mask;

/// Which masks of a request list the property of a family's corner. The mod keeps a cell's own
/// value of each masked property when it writes the same block there, and the game does not work
/// the written cell out again, so a stair that turns under a masked shape would keep the shape it
/// had. A request with such a write lists no corner property for that block, and every other
/// request does, so that a shape the game reworks while the request runs is no difference.
public final class CornerMasks {
  private CornerMasks() {}

  /// The blocks that some cell of the units writes over the same block.
  static Set<String> overThemselves(List<List<Cell>> units) {
    return units.stream()
        .flatMap(List::stream)
        .filter(CornerMasks::isOverItself)
        .map(cell -> cell.write().block())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /// Whether the cell expects the block that it writes.
  static boolean isOverItself(Cell cell) {
    return cell.expect().block().equals(cell.write().block());
  }

  /// The masks of a request of these units: `masks` without the corner property, given by block id
  /// in `corners`, of each block that a cell writes over the same block.
  public static Map<String, Mask> leaveOut(
      Map<String, Mask> masks, Map<String, String> corners, List<List<Cell>> units) {
    var left = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    left.putAll(masks);
    for (String block : overThemselves(units)) {
      Mask mask = left.get(block);
      String corner = corners.get(block);
      if (mask != null && corner != null) {
        List<String> properties =
            mask.properties().stream().filter(property -> !property.equals(corner)).toList();
        left.put(block, new Mask(properties, mask.fields(), mask.transition()));
      }
    }

    return left;
  }
}
