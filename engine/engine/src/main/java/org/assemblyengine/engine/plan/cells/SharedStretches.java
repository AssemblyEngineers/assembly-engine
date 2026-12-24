package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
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
/// stayed in the design: two elements that claim more than half of the span cells that either of
/// them claims in common. An element claims the span cells inside the boxes of its carriers that
/// name the element with the spans. Whether it has a cell in the plan plays no part, since of two
/// copies in one file the later takes every cell, and two in different files are held out for their
/// conflict.
///
/// The claims are counted cell by cell, so the work follows the claimed cells and not the pairs of
/// carriers, which on a long deck with many bridges are far more than the pairs that meet.
final class SharedStretches {
  private static final String AIR = "minecraft:air";

  private static final Comparator<Pair> BY_CLAIMANT =
      Comparator.comparingInt(Pair::first).thenComparingInt(Pair::second);

  private final Map<String, SortedMap<String, List<Box>>> claims;

  /// Two claimants of one element, by their index in the order of names, the lower one first.
  private record Pair(int first, int second) {}

  /// The cells both claimants of a pair claim: their count and the first that a finding lists.
  private static final class Tally {
    private final List<FindingCells.Cell> listed = new ArrayList<>();
    private long count;

    /// Counts a cell, and lists it while there is room, so cells come from the bottom up.
    void add(Position at) {
      if (listed.size() < FindingCells.CAP) {
        listed.add(new FindingCells.Cell(at.x(), at.y(), at.z()));
      }
      count++;
    }

    FindingCells cells() {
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

  /// Adds a finding of `AE4175` at each element of each pair whose claims on the carried element
  /// share more than half of the smaller claim.
  ///
  /// @param carried the element with the spans
  /// @param has the cells that element has, from the bottom up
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
    var tree = new CellTree(inSpans(has, spans));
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

    shared(claimed)
        .forEach((pair, tally) -> {
          if (2 * tally.count > Math.min(sizes[pair.first()], sizes[pair.second()])) {
            String first = claimants.get(pair.first());
            String second = claimants.get(pair.second());
            findings.add(finding(first, second, carried, tally.cells(), places));
            findings.add(finding(second, first, carried, tally.cells(), places));
          }
        });
  }

  /// The cells inside one of the spans, whatever their labels, each once.
  private static List<Position> inSpans(List<Position> has, List<Form.Span> spans) {
    var tree = new CellTree(has);
    spans.forEach(span -> tree.take(span.box()));
    return tree.firstTaken(tree.taken());
  }

  /// What each pair of claimants that meet claims in common.
  private static SortedMap<Pair, Tally> shared(SortedMap<Position, List<Integer>> claimed) {
    var shared = new TreeMap<Pair, Tally>(BY_CLAIMANT);
    for (Map.Entry<Position, List<Integer>> cell : claimed.entrySet()) {
      List<Integer> by = cell.getValue();
      for (int i = 0; i < by.size(); i++) {
        for (int j = i + 1; j < by.size(); j++) {
          shared
              .computeIfAbsent(new Pair(by.get(i), by.get(j)), _ -> new Tally())
              .add(cell.getKey());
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
