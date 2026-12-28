package org.assemblyengine.engine.receipt;

import java.util.BitSet;
import java.util.List;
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

  /// The request scan supplies its air writes without keeping any cells.
  static WaterWrites read(Tree node, long count, BitSet air) {
    var marks = new BitSet();
    int previous = -1;
    for (Tree entry : node.array(1)) {
      int ordinal = Math.toIntExact(entry.integerBetween(0, count - 1));
      if (ordinal <= previous) throw entry.mismatch("must strictly increase");
      if (!air.get(ordinal)) throw entry.mismatch("must name a write of minecraft:air");
      marks.set(ordinal);
      previous = ordinal;
    }
    return new WaterWrites(marks);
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
