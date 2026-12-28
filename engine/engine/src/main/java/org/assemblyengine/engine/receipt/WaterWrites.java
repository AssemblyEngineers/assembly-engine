package org.assemblyengine.engine.receipt;

import java.util.BitSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Position;

/// The receipt's marked air writes. Keep only a bit per ordinal across the store, since a single
/// request can hold millions of cells and its units need not be in spatial order.
public final class WaterWrites {
  static final WaterWrites NONE = new WaterWrites(new BitSet());
  private final BitSet ordinals;

  private WaterWrites(BitSet ordinals) {
    this.ordinals = ordinals;
  }

  /// Count writes in the order actually sent, after stage selection or omission of whole units.
  public static WaterWrites of(List<List<Cell>> units, Predicate<Position> admitsWater) {
    var marks = new BitSet();
    int ordinal = 0;
    for (List<Cell> unit : units) {
      for (Cell cell : unit) {
        if (cell.write().block().equals("minecraft:air") && admitsWater.test(cell.at())) {
          marks.set(ordinal);
        }
        ordinal++;
      }
    }
    return new WaterWrites(marks);
  }

  /// Check the list's shape even when the comparison scope cannot open the competing request.
  static void checkShape(Tree node) {
    scan(node, _ -> {});
  }

  /// Only the full reader can establish the request bounds and the contents of the marked cells.
  static WaterWrites read(Tree node, long count, BitSet air) {
    var marks = new BitSet();
    scan(
        node,
        entry -> {
          int ordinal = Math.toIntExact(entry.integerBetween(0, count - 1));
          if (!air.get(ordinal)) throw entry.mismatch("must name a write of minecraft:air");
          marks.set(ordinal);
        });
    return new WaterWrites(marks);
  }

  /// Check strictly ascending nonnegative ordinals before applying any request-specific checks.
  private static void scan(Tree node, Consumer<Tree> check) {
    long previous = -1;
    for (Tree entry : node.array(1)) {
      long ordinal = entry.integerBetween(0, Long.MAX_VALUE);
      if (ordinal <= previous) throw entry.mismatch("must strictly increase");
      check.accept(entry);
      previous = ordinal;
    }
  }

  /// Whether this request has any marked writes.
  public boolean isEmpty() {
    return ordinals.isEmpty();
  }

  /// Whether the write at this zero-based cell ordinal is marked.
  public boolean contains(int ordinal) {
    return ordinals.get(ordinal);
  }

  /// The canonical list in ascending ordinal order.
  JsonArray json() {
    return new JsonArray(ordinals.stream().<JsonValue>mapToObj(JsonInteger::new).toList());
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof WaterWrites writes && ordinals.equals(writes.ordinals);
  }

  @Override
  public int hashCode() {
    return ordinals.hashCode();
  }
}
