package org.assemblyengine.engine.plan.directory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Counts stage projection work independently of the receipt store and its I/O.
class StageProjectionTest {
  @Test
  void projectingEveryStageDoesWorkProportionalToItsCells() {
    int stages = 256;
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var owner = new PlanCell.Owner("floor", PlanCell.Role.BASE);
    var units = new ArrayList<List<Cell>>();
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    var coOwners = new LinkedHashMap<Position, List<String>>();
    for (int i = 0; i < stages; i++) {
      var at = new Position(i, 0, 0);
      units.add(List.of(new Cell(at, air, stone)));
      owners.put(at, owner);
      coOwners.put(at, List.of("wall"));
    }

    var stageCounts = new CountedList<>(Collections.nCopies(stages, 1));
    var offsets = new Staging(1, stageCounts).offsets();
    var writes = new CountedList<>(units);
    var primary = new CountedMap<>(owners);
    var shared = new CountedMap<>(coOwners);

    // Select out of write order so a stage cannot depend on a previous projection.
    for (int i = stages - 1; i >= 0; i--) {
      var view = PlanCellLayout.stageCells(offsets.units(writes, i), List.of(), primary, shared);
      var at = units.get(i).getFirst().at();
      assertEquals(List.of(units.get(i)), view.units());
      assertEquals(Map.of(at, owner), view.owners());
      assertEquals(Map.of(at, List.of("wall")), view.coOwners());
    }

    assertEquals(stages, stageCounts.reads, "one pass to index the counts");
    assertEquals(stages, primary.reads, "one primary owner lookup per cell");
    assertEquals(stages, shared.reads, "one co-owner lookup per cell");
    assertTrue(writes.reads <= 3 * stages, "unit reads: " + writes.reads);
  }

  /// Counts element reads through slices as well as direct lookups.
  private static final class CountedList<T> extends AbstractList<T> implements RandomAccess {
    private final List<T> values;
    private int reads;

    private CountedList(List<T> values) {
      this.values = values;
    }

    @Override
    public T get(int index) {
      reads++;
      return values.get(index);
    }

    @Override
    public int size() {
      return values.size();
    }
  }

  /// Distinguishes looking up a position from scanning the ownership index.
  private static final class CountedMap<T> extends AbstractMap<Position, T> {
    private final Map<Position, T> values;
    private int reads;

    private CountedMap(Map<Position, T> values) {
      this.values = values;
    }

    @Override
    public T get(Object key) {
      reads++;
      return values.get(key);
    }

    @Override
    public int size() {
      return values.size();
    }

    @Override
    public Set<Entry<Position, T>> entrySet() {
      // Charge the full scan when a projection asks to enumerate the ownership index.
      reads += values.size();
      return values.entrySet();
    }
  }
}
