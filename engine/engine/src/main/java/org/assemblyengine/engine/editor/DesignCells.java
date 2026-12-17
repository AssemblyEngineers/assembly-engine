package org.assemblyengine.engine.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// What every element of a compile plans to set, as maximal runs along X in ascending y, then z,
/// then x. A cell has one run: the content of its owner, or the conflict of its contenders. The
/// cells the plan leaves alone because they are in place already, and the cells of elements held
/// out of the plan, are here too, marked as such, so a client that wants the plan's own cells
/// ignores them.
///
/// @param runs the runs, each cell in at most one
public record DesignCells(List<Run> runs) {
  /// No cell.
  public static final DesignCells NONE = new DesignCells(List.of());

  /// Copies the runs.
  public DesignCells {
    runs = List.copyOf(runs);
  }

  /// A run of adjacent cells along X that agree in everything but their place.
  public sealed interface Run permits Owned, Conflict {
    /// The x of the first cell.
    long x();

    /// The y of every cell.
    long y();

    /// The z of every cell.
    long z();

    /// The count of cells, at least 1.
    long length();

    /// The same cells starting at `x` and `length` long, a part of this run.
    Run part(long x, long length);

    /// Whether `next`, one cell, is the cell after this run's last and agrees with the run.
    boolean continuedBy(Run next);
  }

  /// What an element with a cell sets it to.
  public enum Role {
    /// The cell is set to a block other than `minecraft:air`.
    WRITE,
    /// The cell is set to `minecraft:air`.
    CLEAR
  }

  /// Cells that an element gets.
  ///
  /// @param role `CLEAR` exactly when the block is `minecraft:air`
  /// @param block the block the plan sets the cell to, with the properties its family predicts
  /// @param properties the value of each property, empty for a clear
  /// @param owner the element that gets the cell
  /// @param held whether the owner is held out of the plan
  /// @param inPlace whether the world holds the content already and the owner is not held
  public record Owned(
      long x,
      long y,
      long z,
      long length,
      Role role,
      String block,
      Map<String, String> properties,
      String owner,
      boolean held,
      boolean inPlace)
      implements Run {
    /// Copies the properties.
    public Owned {
      properties = Map.copyOf(properties);
    }

    @Override
    public Owned part(long start, long count) {
      return new Owned(start, y, z, count, role, block, properties, owner, held, inPlace);
    }

    @Override
    public boolean continuedBy(Run next) {
      return next instanceof Owned other
          && y == other.y
          && z == other.z
          && x + length == other.x
          && role == other.role
          && block.equals(other.block)
          && properties.equals(other.properties)
          && owner.equals(other.owner)
          && held == other.held
          && inPlace == other.inPlace;
    }
  }

  /// Cells that two or more elements set and cannot share. They have no content.
  ///
  /// @param elements the names of the contenders in code point order, two or more
  public record Conflict(long x, long y, long z, long length, List<String> elements)
      implements Run {
    /// Copies the contenders.
    public Conflict {
      elements = List.copyOf(elements);
    }

    @Override
    public Conflict part(long start, long count) {
      return new Conflict(start, y, z, count, elements);
    }

    @Override
    public boolean continuedBy(Run next) {
      return next instanceof Conflict other
          && y == other.y
          && z == other.z
          && x + length == other.x
          && elements.equals(other.elements);
    }
  }

  /// The cells whose coordinates each lie between the corners' on that axis, both included.
  public record Region(long minX, long minY, long minZ, long maxX, long maxY, long maxZ) {
    /// Checks that no minimum is past its maximum.
    public Region {
      if (minX > maxX || minY > maxY || minZ > maxZ) {
        throw new IllegalArgumentException("a region's minimum is past its maximum on an axis");
      }
    }
  }

  /// The runs cut to the cells in a region: each run keeps the part of it inside, so a cut run is
  /// still maximal, and the order is kept.
  public DesignCells within(Region region) {
    var kept = new ArrayList<Run>();
    for (Run run : runs) {
      boolean inside =
          run.y() >= region.minY()
              && run.y() <= region.maxY()
              && run.z() >= region.minZ()
              && run.z() <= region.maxZ();
      long first = Math.max(run.x(), region.minX());
      long last = Math.min(run.x() + run.length() - 1, region.maxX());
      if (inside && first <= last) {
        kept.add(
            first == run.x() && last == run.x() + run.length() - 1
                ? run
                : run.part(first, last - first + 1));
      }
    }

    return new DesignCells(kept);
  }
}
