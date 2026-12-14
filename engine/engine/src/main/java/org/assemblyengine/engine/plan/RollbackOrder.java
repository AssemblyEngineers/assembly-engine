package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;

/// The order in which a rollback sends the undos of an apply request. An undo is the unit a
/// rollback sends for a unit of the request: the same cells in reverse order, each writing what the
/// apply found.
///
/// A rollback reads no plan, so apply works the order out from the request it sends and records it
/// in the receipt. Plain reverse order would put a restored liquid before a bank that the same
/// rollback restores beside it, and the liquid would flow into the bank's cell. So an undo that
/// restores a liquid waits behind every undo that restores none and is free to go, unless it holds
/// another undo back.
///
/// An undo holds back another when the plan's unit of the second holds back the plan's unit of the
/// first (a block placed against another is removed first on a rollback), or when it restores a
/// liquid and the other writes a falling block directly over one of its cells. Among the undos that
/// can go next, the one first by rank goes first, then the one at the higher position of the
/// request. The ranks are 0 for the undo of a unit that wrote a liquid and restores none, 1 for any
/// other undo that restores none, 2 for one that restores a liquid and holds another back, and 3
/// for one that restores a liquid and holds none back, which is late.
public final class RollbackOrder {
  private static final int REMOVES_LIQUID = 0;
  private static final int RESTORES_NONE = 1;
  private static final int LIQUID_SUPPORT = 2;
  private static final int LATE = 3;

  private RollbackOrder() {}

  /// The positions of the request's `units`, counted from 0, each once, in the order a rollback
  /// sends their undos.
  ///
  /// @param units the units of the request in the order apply sends them, each cell holding the
  ///   content the plan found as its `expect` and the content it sets as its `write`
  /// @param registry the registry dump whose support traits give the holds between the units
  /// @param families the block pack families, whose physics roles say which blocks fall
  public static List<Integer> of(List<List<Cell>> units, Registry registry, List<Family> families) {
    return of(units, registry, Planner.fallingBlocks(families));
  }

  /// The order as [#of(List, Registry, List)] gives it, for the blocks that fall named directly.
  static List<Integer> of(List<List<Cell>> units, Registry registry, Set<String> falling) {
    var holds = new Holds(units, registry, falling);
    for (int unit = 0; unit < units.size(); unit++) {
      for (Cell cell : units.get(unit)) {
        holds.add(unit, cell);
      }
    }

    int[] rank = ranks(units, holds);
    Comparator<Integer> priority =
        Comparator.comparingInt((Integer unit) -> rank[unit]).thenComparingInt(unit -> -unit);

    return WriteOrder.sequence(holds.after, holds.before, priority);
  }

  /// The rank of each undo. An undo is late when it restores a liquid and holds no other undo back;
  /// the holds of an undo on itself are never recorded.
  private static int[] ranks(List<List<Cell>> units, Holds holds) {
    int[] rank = new int[units.size()];
    for (int unit = 0; unit < units.size(); unit++) {
      boolean wroteLiquid =
          units.get(unit).stream().anyMatch(cell -> WriteOrder.holdsLiquid(cell.write()));
      if (holds.restores[unit]) {
        rank[unit] = holds.after.get(unit).isEmpty() ? LATE : LIQUID_SUPPORT;
      } else {
        rank[unit] = wroteLiquid ? REMOVES_LIQUID : RESTORES_NONE;
      }
    }

    return rank;
  }

  /// The holds between the undos of a request, found a cell at a time.
  private static final class Holds {
    // The undos each undo holds back, and the undos that hold it back.
    private final List<List<Integer>> after = new ArrayList<>();
    private final List<List<Integer>> before = new ArrayList<>();
    // Which undos restore a liquid: those whose cells found one, since an undo writes back what the
    // apply found.
    private final boolean[] restores;
    private final Map<Position, Integer> unitAt = new LinkedHashMap<>();
    private final Registry registry;
    private final Set<String> falling;

    /// The holds of `units`, which has no hold until [#add] is given its cells.
    Holds(List<List<Cell>> units, Registry registry, Set<String> falling) {
      this.registry = registry;
      this.falling = falling;
      this.restores = new boolean[units.size()];

      for (int unit = 0; unit < units.size(); unit++) {
        after.add(new ArrayList<>());
        before.add(new ArrayList<>());
        for (Cell cell : units.get(unit)) {
          unitAt.put(cell.at(), unit);
          restores[unit] |= WriteOrder.holdsLiquid(cell.expect());
        }
      }
    }

    /// Adds the holds the cell of unit `unit` gives between that unit's undo and the others'.
    void add(int unit, Cell cell) {
      // The apply set this cell against a cell of another unit, so that unit's plan holds this one
      // back, and this undo goes before that one.
      Optional<Integer> placedOn = supporting(cell.at(), cell.write());
      if (placedOn.isPresent() && placedOn.get() != unit) {
        WriteOrder.hold(after, before, unit, placedOn.get());
      }

      // The apply removed this cell from against a cell of another unit, so this unit's plan holds
      // that one back, and that undo goes before this one.
      Optional<Integer> removedFrom = supporting(cell.at(), cell.expect());
      if (removedFrom.isPresent() && removedFrom.get() != unit) {
        WriteOrder.hold(after, before, removedFrom.get(), unit);
      }

      // Sand has no support trait, so the cell under a falling block is found by position.
      Integer under = unitAt.get(offset(cell.at(), Registry.Direction.DOWN));
      if (falling.contains(cell.expect().block())
          && under != null
          && under != unit
          && restores[under]) {
        WriteOrder.hold(after, before, under, unit);
      }
    }

    /// The unit of the cell that a content at a position stands on, hangs from or is attached to,
    /// when that cell is a cell of the request.
    private Optional<Integer> supporting(Position at, Content content) {
      Registry.Family family = registry.blocks().get(content.block());
      if (family == null) {
        return Optional.empty();
      }

      return family
          .traits()
          .supportOf(content.properties())
          .map(direction -> offset(at, direction))
          .map(unitAt::get);
    }

    private static Position offset(Position at, Registry.Direction direction) {
      return new Position(
          at.x() + direction.dx(), at.y() + direction.dy(), at.z() + direction.dz());
    }
  }
}
