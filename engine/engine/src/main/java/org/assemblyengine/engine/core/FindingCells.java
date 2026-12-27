package org.assemblyengine.engine.core;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/// The cells of the world a finding is about, kept beside its message because a message holds no
/// coordinate. They are the lowest [#CAP] of the cells found, distinct and in ascending order of y,
/// then z, then x, with the count of the cells that were found and are not listed.
///
/// @param listed the cells, ascending and distinct, at most [#CAP]
/// @param omitted how many more cells were found, positive only for a full list
public record FindingCells(List<Cell> listed, long omitted) implements Comparable<FindingCells> {
  /// The most cells a finding lists.
  public static final int CAP = 16;

  private static final Set<Code> HAVE_CELLS =
      Set.of(
          Code.PHYSICAL_COMPONENT,
          Code.PHYSICAL_FLOATING_BUILD,
          Code.PLAN_SUPPORT,
          Code.PHYSICAL_FALLING,
          Code.PHYSICAL_LEAF,
          Code.PHYSICAL_UNCARRIED_SPAN,
          Code.PHYSICAL_SHARED_STRETCH,
          Code.PLAN_STILL_BUILT,
          Code.TAKEN_FROM_SOLVED,
          Code.RULE_EXTENSION,
          Code.RULE_FINISHED,
          Code.APPLY_NOT_PUT_BACK);

  /// A finding about no cell.
  public static final FindingCells NONE = new FindingCells(List.of(), 0);

  /// A cell of the world, which orders by y, then z, then x as a cell file does.
  ///
  /// @param x the x coordinate
  /// @param y the y coordinate
  /// @param z the z coordinate
  public record Cell(long x, long y, long z) implements Comparable<Cell> {
    private static final Comparator<Cell> ASCENDING =
        Comparator.comparingLong(Cell::y).thenComparingLong(Cell::z).thenComparingLong(Cell::x);

    @Override
    public int compareTo(Cell other) {
      return ASCENDING.compare(this, other);
    }
  }

  /// Checks that the cells are in order, within the cap, and that only a full list leaves cells
  /// out.
  ///
  /// @throws EngineFault when they are not, which is a bug in the engine
  public FindingCells {
    listed = List.copyOf(listed);
    boolean ordered = true;
    for (int i = 1; i < listed.size(); i++) {
      ordered &= listed.get(i - 1).compareTo(listed.get(i)) < 0;
    }

    if (!ordered || listed.size() > CAP || omitted < 0 || (omitted > 0 && listed.size() != CAP)) {
      throw new EngineFault("finding-cells-ordered-and-capped", listed + " and " + omitted);
    }
  }

  /// The cells found, put in order, made distinct and cut to the cap.
  ///
  /// @param found the cells in any order, possibly with repeats
  public static FindingCells of(Collection<Cell> found) {
    var distinct = new TreeSet<>(found);
    var kept = distinct.stream().limit(CAP).toList();

    return new FindingCells(kept, distinct.size() - kept.size());
  }

  /// Whether a finding of the code can have cells: the physical rules of the component, the support
  /// of a block the plan does not write, a falling block and a leaf, a span nothing carries, a
  /// stretch that two elements carry, the blocks a deleted element leaves standing, the cells taken
  /// from a solved element, a rule an extension registered, and the cells a failed transaction
  /// could not put back.
  public static boolean takenBy(Code code) {
    return HAVE_CELLS.contains(code);
  }

  /// Whether the finding has at least one cell.
  public boolean any() {
    return !listed.isEmpty();
  }

  /// By the cells one by one, a list that is the start of another first, and then by the count of
  /// the cells left out.
  @Override
  public int compareTo(FindingCells other) {
    int common = Math.min(listed.size(), other.listed.size());
    for (int i = 0; i < common; i++) {
      int order = listed.get(i).compareTo(other.listed.get(i));
      if (order != 0) {
        return order;
      }
    }

    int byLength = Integer.compare(listed.size(), other.listed.size());
    return byLength != 0 ? byLength : Long.compare(omitted, other.omitted);
  }
}
