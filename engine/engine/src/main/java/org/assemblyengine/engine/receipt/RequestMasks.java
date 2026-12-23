package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;

/// How a request to a mod of each protocol masks the properties the game predicts from the blocks
/// around a cell: the property of a family's corner and of its post.
///
/// A mod that takes `predicted` is given them there, so that no comparison with expected content
/// sees them and no write keeps them. An older mod keeps a cell's own value of every masked
/// property when it writes the same block there, and the game does not work the written cell out
/// again, so a stair turned under a masked shape would keep the shape it had. A request to such a
/// mod with a write of that kind lists no corner property for the block, and every other request
/// does, so that a shape the game reworks while the request runs is no difference.
public final class RequestMasks {
  private RequestMasks() {}

  /// Which form of mask the server a request goes to reads.
  public enum Form {
    /// A server that takes `predicted`.
    PREDICTING,
    /// A server that takes none.
    WITHOUT_PREDICTED;

    /// The form of the server that answered `info`.
    public static Form of(Info info) {
      return info.takesPredicted() ? PREDICTING : WITHOUT_PREDICTED;
    }
  }

  /// The blocks that some cell of the units writes over the same block.
  static Set<String> overThemselves(List<List<Cell>> units) {
    return units.stream()
        .flatMap(List::stream)
        .filter(RequestMasks::isOverItself)
        .map(cell -> cell.write().block())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /// Whether the cell expects the block that it writes.
  static boolean isOverItself(Cell cell) {
    return cell.expect().block().equals(cell.write().block());
  }

  /// The masks of a request to a mod that takes `predicted`: the property that `corners` and
  /// `posts` give a block, by block id, goes under `predicted` and out of `properties`, after what
  /// the mask predicts already.
  public static Map<String, Mask> predicting(
      Map<String, Mask> masks, Map<String, String> corners, Map<String, String> posts) {
    var predicting = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Mask> entry : masks.entrySet()) {
      Mask mask = entry.getValue();
      var worked = new ArrayList<>(mask.predicted());
      Stream.of(corners.get(entry.getKey()), posts.get(entry.getKey()))
          .filter(Objects::nonNull)
          .filter(property -> !worked.contains(property))
          .forEach(worked::add);
      List<String> owned =
          mask.properties().stream().filter(property -> !worked.contains(property)).toList();
      predicting.put(entry.getKey(), mask.withProperties(owned, worked));
    }

    return predicting;
  }

  /// The masks of a request of these units to a mod that takes no `predicted`: `masks` without the
  /// corner property, given by block id in `corners`, of each block that a cell writes over the
  /// same block.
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
        left.put(block, mask.withProperties(properties, mask.predicted()));
      }
    }

    return left;
  }

  /// The masks a request to a mod that takes no `predicted` starts from, given those of a request
  /// that may predict: each predicted property goes back to `properties`, except for a block in
  /// `over`, which a cell writes over the same block, so that the write gives it.
  static Map<String, Mask> unpredicted(Map<String, Mask> masks, Set<String> over) {
    var unpredicted = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Mask> entry : masks.entrySet()) {
      unpredicted.put(entry.getKey(), unpredicted(entry.getKey(), entry.getValue(), over));
    }

    return unpredicted;
  }

  /// The mask of one block of [#unpredicted(Map, Set)].
  static Mask unpredicted(String block, Mask mask, Set<String> over) {
    var properties = new ArrayList<>(mask.properties());
    if (!over.contains(block)) {
      properties.addAll(mask.predicted());
    }

    return mask.withProperties(properties, List.of());
  }
}
