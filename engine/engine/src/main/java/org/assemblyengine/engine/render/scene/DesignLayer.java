package org.assemblyengine.engine.render.scene;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.sync.protocol.Content;

/// The design layer of a scene: the cells of the design cells of a compile. A cell that an element
/// sets is drawn from the content the plan gives it, a cell that clears is a flat green cube and a
/// cell whose contenders conflict a flat red one, and the flat cubes hide nothing. Every quad of a
/// cell carries a mark that says why the cell is in the layer, and a cell with no run is not in it.
public final class DesignLayer implements SceneLayer {
  /// The color of a cell that clears, `0xRRGGBB`.
  public static final int CLEAR_TINT = 0x33CC66;

  /// The color of a cell whose contenders conflict.
  public static final int CONFLICT_TINT = 0xE53935;

  /// The mark of a cell set by an element that is not held, written and not in place.
  public static final int WRITTEN = 1;

  /// The mark of a cell the world holds already.
  public static final int IN_PLACE = 2;

  /// The mark of a cell of an element held out of the plan.
  public static final int HELD = 3;

  /// The mark of a cell that clears.
  public static final int CLEARED = 4;

  /// The mark of a cell whose contenders conflict.
  public static final int CONFLICT = 5;

  // The columns along each edge of a tile.
  private static final int COLUMNS = 64;

  private final List<DesignCells.Run> runs;
  private final List<SceneItem> items;

  /// The layer of the design cells, whose runs are in ascending y, z and x.
  public DesignLayer(DesignCells cells) {
    this.runs = cells.runs();

    var drawn = new ArrayList<SceneItem>();
    for (DesignCells.Run run : runs) {
      drawn.add(item(run));
    }

    this.items = drawn;
  }

  /// The design cells that decide the tile `(tx, tz)`: the runs in its columns and in the ring of
  /// cells around them, which is one cell wide, since a face is left out only against the cell
  /// beside it.
  public static DesignCells ring(DesignCells cells, int tx, int tz) {
    long west = (long) COLUMNS * tx - 1;
    long north = (long) COLUMNS * tz - 1;
    var ring =
        new DesignCells.Region(
            west, Long.MIN_VALUE, north, west + COLUMNS + 1, Long.MAX_VALUE, north + COLUMNS + 1);

    return cells.within(ring);
  }

  @Override
  public Optional<SceneItem> at(int x, int y, int z) {
    int low = 0;
    int high = runs.size() - 1;

    // The last run that starts at or before the cell, by y, then z, then x.
    int found = -1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      if (compare(runs.get(middle), x, y, z) <= 0) {
        found = middle;
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }

    if (found < 0) {
      return Optional.empty();
    }

    DesignCells.Run run = runs.get(found);
    boolean inside = run.y() == y && run.z() == z && x < run.x() + run.length();
    return inside ? Optional.of(items.get(found)) : Optional.empty();
  }

  @Override
  public void cells(int tx, int tz, Visitor visitor) {
    long west = (long) COLUMNS * tx;
    long north = (long) COLUMNS * tz;

    for (int i = 0; i < runs.size(); i++) {
      DesignCells.Run run = runs.get(i);
      if (run.z() < north || run.z() >= north + COLUMNS) {
        continue;
      }

      long first = Math.max(run.x(), west);
      long last = Math.min(run.x() + run.length() - 1, west + COLUMNS - 1);
      for (long x = first; x <= last; x++) {
        visitor.visit(
            Math.toIntExact(x), Math.toIntExact(run.y()), Math.toIntExact(run.z()), items.get(i));
      }
    }
  }

  /// The order of a run's first cell against a cell, by y, then z, then x.
  private static int compare(DesignCells.Run run, int x, int y, int z) {
    int byY = Long.compare(run.y(), y);
    if (byY != 0) {
      return byY;
    }

    int byZ = Long.compare(run.z(), z);
    return byZ != 0 ? byZ : Long.compare(run.x(), x);
  }

  /// What the layer holds at each cell of a run.
  private static SceneItem item(DesignCells.Run run) {
    return switch (run) {
      case DesignCells.Conflict _ -> new SceneItem.Flat(CONFLICT_TINT, CONFLICT);
      case DesignCells.Owned owned when owned.held() -> draw(owned, HELD);
      case DesignCells.Owned owned when owned.role() == DesignCells.Role.CLEAR ->
          new SceneItem.Flat(CLEAR_TINT, CLEARED);
      case DesignCells.Owned owned -> draw(owned, owned.inPlace() ? IN_PLACE : WRITTEN);
    };
  }

  /// A cell of an owner drawn from its content, or as the green cube when it clears.
  private static SceneItem draw(DesignCells.Owned owned, int mark) {
    return owned.role() == DesignCells.Role.CLEAR
        ? new SceneItem.Flat(CLEAR_TINT, mark)
        : new SceneItem.Block(new Content.Plain(owned.block(), owned.properties()), mark);
  }
}
