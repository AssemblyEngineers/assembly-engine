package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Finds the elements that carry one stretch of another, such as a bridge and a copy of it that
/// stayed in the design. An element claims the cells of the other element inside the boxes of its
/// carriers that name it, whether or not they lie in a span, so that a wall that goes on from a
/// bridge over standing ground shares little of what it claims. Two elements share a stretch when
/// the cells both claim are more than half of the smaller of their two claims, and one of those
/// cells lies in a span. Whether a claimant has a cell in the plan plays no part, since of two
/// copies in one file the later takes every cell, and two in different files are held out for their
/// conflict.
///
/// Cells with the same claimants are counted as one group, so the work for a pair follows the
/// groups its two claimants share and not their cells.
final class SharedStretches {
  private static final String AIR = "minecraft:air";

  private static final Comparator<Pair> BY_CLAIMANT =
      Comparator.comparingInt(Pair::first).thenComparingInt(Pair::second);

  private final Map<String, SortedMap<String, List<Box>>> claims;

  /// Two claimants of one element, by their index in the order of names, the lower one first.
  record Pair(int first, int second) {}

  /// The cells that exactly one list of claimants claims: their count, the lowest of them, and
  /// whether one lies in a span.
  private static final class Group {
    private final List<Position> lowest = new ArrayList<>();
    private long count;
    private boolean spanned;

    /// Counts a cell, and keeps it while a finding could list it. Cells come from the bottom up.
    void add(Position at) {
      if (lowest.size() < FindingCells.CAP) {
        lowest.add(at);
      }
      count++;
    }
  }

  /// The cells both claimants of a pair claim, as the groups that hold them.
  static final class Tally {
    private final List<Group> groups = new ArrayList<>();
    private long count;
    private boolean spanned;

    private void add(Group group) {
      groups.add(group);
      count += group.count;
      spanned |= group.spanned;
    }

    /// The cells a finding lists. The lowest of all are among the lowest of each group.
    FindingCells cells() {
      List<FindingCells.Cell> listed =
          groups.stream()
              .flatMap(group -> group.lowest.stream())
              .sorted(BOTTOM_UP)
              .limit(FindingCells.CAP)
              .map(at -> new FindingCells.Cell(at.x(), at.y(), at.z()))
              .toList();

      return new FindingCells(listed, count - listed.size());
    }
  }

  /// Judges the claims of the elements that claim cells.
  ///
  /// @param claims the boxes of their carriers, by the element carried and then by the claimant
  SharedStretches(Map<String, SortedMap<String, List<Box>>> claims) {
    this.claims = claims;
  }

  /// Whether the element's forms set a cell to a block other than air, or hold columns or a guarded
  /// solid of one, under a role its `owns` block keeps, without which its carriers claim nothing.
  /// What columns and a guarded solid set depends on the stored blocks, so they claim by being
  /// there, and the answer does not change once their blocks stand.
  static boolean claims(Lowered.Composed element) {
    return element.carrying().columns()
        || element.carrying().guarded()
        || element.cells().values().stream().anyMatch(cell -> !cell.block().equals(AIR));
  }

  /// The boxes that hold every cell claimed of the element, empty when fewer than two elements
  /// claim it and so no pair is judged.
  List<Box> claimed(String carried) {
    SortedMap<String, List<Box>> on = claims.get(carried);

    return on == null || on.size() < 2
        ? List.of()
        : on.values().stream().flatMap(List::stream).toList();
  }

  /// Adds a finding of `AE4175` at each element of each pair that shares a stretch of the carried
  /// element.
  ///
  /// @param carried the element with the spans
  /// @param has the cells that element has in its spans and in the boxes [#claimed] gives, from the
  ///   bottom up
  /// @param spans its spans
  /// @param places the place of each element, by name
  void judge(
      String carried,
      List<Position> has,
      List<Form.Span> spans,
      Map<String, Place.Position> places,
      List<Finding> findings) {
    SortedMap<String, List<Box>> on = claims.get(carried);
    if (on == null || on.size() < 2) {
      return;
    }

    var claimants = new ArrayList<String>(on.size());
    var sizes = new long[on.size()];
    // The claimants of each claimed cell, by their index.
    var claimed = new TreeMap<Position, List<Integer>>(BOTTOM_UP);
    var tree = new CellTree(has);
    for (Map.Entry<String, List<Box>> claim : on.entrySet()) {
      int claimant = claimants.size();
      claimants.add(claim.getKey());
      claim.getValue().forEach(tree::take);
      sizes[claimant] = tree.taken();
      for (Position at : tree.firstTaken(tree.taken())) {
        claimed.computeIfAbsent(at, _ -> new ArrayList<>()).add(claimant);
      }
      tree.release();
    }

    shared(claimed, inSpans(has, spans))
        .forEach((pair, tally) -> {
          if (tally.spanned
              && 2 * tally.count > Math.min(sizes[pair.first()], sizes[pair.second()])) {
            String first = claimants.get(pair.first());
            String second = claimants.get(pair.second());
            FindingCells cells = tally.cells();
            findings.add(finding(first, second, carried, cells, places));
            findings.add(finding(second, first, carried, cells, places));
          }
        });
  }

  /// The cells inside one of the spans, whatever their labels.
  private static SortedSet<Position> inSpans(List<Position> has, List<Form.Span> spans) {
    var tree = new CellTree(has);
    spans.forEach(span -> tree.take(span.box()));
    var inside = new TreeSet<Position>(BOTTOM_UP);
    inside.addAll(tree.firstTaken(tree.taken()));
    return inside;
  }

  /// What each pair of claimants that meet claims in common.
  ///
  /// @param claimed the claimants of each claimed cell, by their index and the lowest first
  /// @param inSpans the cells that lie in a span
  static SortedMap<Pair, Tally> shared(
      SortedMap<Position, List<Integer>> claimed, SortedSet<Position> inSpans) {
    // In the order of the lowest cell of each, since the cells are read from the bottom up.
    var groups = new LinkedHashMap<List<Integer>, Group>();
    for (Map.Entry<Position, List<Integer>> cell : claimed.entrySet()) {
      if (cell.getValue().size() > 1) {
        Group group = groups.computeIfAbsent(cell.getValue(), _ -> new Group());
        group.add(cell.getKey());
        group.spanned |= inSpans.contains(cell.getKey());
      }
    }

    var shared = new TreeMap<Pair, Tally>(BY_CLAIMANT);
    for (Map.Entry<List<Integer>, Group> group : groups.entrySet()) {
      List<Integer> by = group.getKey();
      for (int i = 0; i < by.size(); i++) {
        for (int j = i + 1; j < by.size(); j++) {
          shared
              .computeIfAbsent(new Pair(by.get(i), by.get(j)), _ -> new Tally())
              .add(group.getValue());
        }
      }
    }

    return shared;
  }

  /// The finding at one claimant of a pair, which names the other and the element they carry.
  private static Finding finding(
      String claimant,
      String other,
      String carried,
      FindingCells cells,
      Map<String, Place.Position> places) {
    return new Finding.Named(
        Code.PHYSICAL_SHARED_STRETCH,
        Cause.SHARED_STRETCH,
        Objects.requireNonNull(places.get(claimant), "the place of " + claimant),
        claimant,
        cells,
        other + " on " + carried);
  }
}
