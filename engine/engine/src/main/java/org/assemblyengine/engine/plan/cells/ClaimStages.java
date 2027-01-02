package org.assemblyengine.engine.plan.cells;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;

/// Derive the same stage footprint from a locked comparison or a checked directory. Only the
/// ordered write units fix stage boundaries. Confirmations and releases belong to stage zero.
final class ClaimStages {
  private final Map<Position, PlanRow> rows = new TreeMap<>();
  private final Map<Position, Integer> anchors = new LinkedHashMap<>();
  private final Map<Position, Set<Position>> units = new LinkedHashMap<>();
  private final Map<Position, Set<Position>> reads = new LinkedHashMap<>();

  /// A row's stage is an output, never an input to the partition.
  static List<PlanRow> partition(
      String assembly,
      List<PlanRow> rows,
      List<PlanCell> cells,
      List<List<WriteCell>> order,
      Staging split,
      Registry registry,
      int maxRows) {
    checkEarlier(assembly, rows, split);
    var stages = new ClaimStages();
    for (var row : rows) {
      stages.rows.put(row.at(), row);
      stages.reads.put(row.at(), new LinkedHashSet<>());
      stages.units.put(row.at(), new LinkedHashSet<>());
    }
    for (var cell : cells) {
      if (!(cell instanceof WriteCell)) stages.anchors.put(cell.at(), 0);
    }
    int next = 0;
    for (int stage = 0; stage < split.stages().size(); stage++) {
      int end = next + split.stages().get(stage);
      for (var unit : order.subList(next, end)) {
        for (var write : unit) stages.anchors.put(write.at(), stage);
      }
      next = end;
    }
    for (var row : rows) stages.dependencies(row);
    for (var unit : order) {
      for (var write : unit) stages.visible(write, registry);
    }
    stages.assign();
    return stages.projections(maxRows);
  }

  /// A legacy unit can link an unowned position to a later write. Its dependencies cannot be
  /// partitioned from the plan rows alone. A single request still checks the full footprint.
  private static void checkEarlier(String assembly, List<PlanRow> rows, Staging split) {
    if (split.stages().isEmpty()) return;
    for (var row : rows) {
      if (row.before().flatMap(State::legacy).isEmpty()) continue;
      var owner = row.before().orElseThrow().result().owner().orElseThrow();
      var older = ClaimComposition.assembly(owner.element());
      if (!older.equals(assembly)) {
        throw new IllegalArgumentException(
            "Apply "
                + older
                + " again before staging this plan. "
                + "Its earlier records at "
                + row.at()
                + " lack unit and support details.");
      }
      if (split.stages().size() > 1) {
        throw new IllegalArgumentException(
            "Apply the last built design of "
                + assembly
                + " again before staging this change, or split the change into separate plans. "
                + "Its earlier records at "
                + row.at()
                + " lack unit and support details.");
      }
    }
  }

  /// A changed contribution binds all changes of its unit together. An unchanged contender requires
  /// its other members as reads but cannot force independent writes into one stage.
  private void dependencies(PlanRow row) {
    var at = row.at();
    var before = row.before().map(State::claims).orElse(List.of());
    var after = row.after().map(State::claims).orElse(List.of());
    for (var side : List.of(before, after, row.design())) {
      for (var claim : side) {
        for (var member : claim.unit()) {
          require(at, member);
          if (before.contains(claim) != after.contains(claim) && changed(member)) {
            Objects.requireNonNull(units.get(at)).add(member);
            Objects.requireNonNull(units.get(member)).add(at);
          }
        }
        for (var support : claim.supports()) {
          require(at, support);
          if (changed(support) && before.contains(claim)) require(support, at);
        }
      }
    }
  }

  private boolean changed(Position at) {
    var row = Objects.requireNonNull(rows.get(at));
    return !row.before().equals(row.after());
  }

  /// The stage must include the lookup even if the position is empty.
  private void require(Position at, Position dependency) {
    if (!rows.containsKey(dependency)) {
      throw new IllegalArgumentException("Missing dependency " + dependency + " at " + at);
    }
    Objects.requireNonNull(reads.get(at)).add(dependency);
  }

  /// Restores can need registry supports and partners without a new design contribution. A
  /// dependent must be placed after its support and removed before its former support.
  private void visible(WriteCell write, Registry registry) {
    var at = write.at();
    int stage = Objects.requireNonNull(anchors.get(at));
    for (var content : List.of(write.from(), write.to())) {
      CellPartners.partnerOf(registry, content)
          .ifPresent(side -> require(at, CellPrediction.step(at, side)));
    }
    CellPartners.support(registry, at, write.to())
        .ifPresent(support -> {
          require(at, support);
          if (anchors.getOrDefault(support, 0) > stage) {
            throw new IllegalArgumentException("Support follows its dependent at " + at);
          }
        });
    CellPartners.support(registry, at, write.from())
        .ifPresent(support -> {
          if (anchors.getOrDefault(support, stage) < stage) {
            throw new IllegalArgumentException("Support removed before its dependent at " + at);
          }
        });
  }

  /// Propagate the fixed boundaries through linked changes before assigning index-only changes.
  private void assign() {
    var pending = new ArrayDeque<>(anchors.keySet());
    while (!pending.isEmpty()) {
      var at = pending.removeFirst();
      var stage = anchors.get(at);
      for (var member : Objects.requireNonNull(units.get(at))) {
        var previous = anchors.putIfAbsent(member, stage);
        if (previous == null) pending.addLast(member);
        else if (!previous.equals(stage)) {
          throw new IllegalArgumentException("A changed unit spans multiple stages at " + member);
        }
      }
    }
    for (var at : rows.keySet()) {
      if (changed(at)) anchors.putIfAbsent(at, 0);
    }
  }

  /// Keep dependency reads ordered within each stage. Only an otherwise unused lookup needs a
  /// default stage. The closed footprint can include empty positions that have no contribution.
  private List<PlanRow> projections(int maxRows) {
    var stages = new TreeMap<Integer, Set<Position>>();
    anchors.forEach(
        (at, stage) -> stages.computeIfAbsent(stage, _ -> new LinkedHashSet<>()).add(at));
    var covered = new LinkedHashSet<Position>();
    int remaining = maxRows;
    for (var entry : stages.entrySet()) {
      var positions = entry.getValue();
      extend(entry.getKey(), positions, remaining);
      remaining -= positions.size();
      covered.addAll(positions);
    }
    var zero = stages.computeIfAbsent(0, _ -> new LinkedHashSet<>());
    int prior = zero.size();
    for (var at : rows.keySet()) {
      if (!covered.contains(at)) zero.add(at);
    }
    extend(0, zero, remaining + prior);
    var result = new ArrayList<PlanRow>();
    stages.forEach((stage, positions) ->
        positions.stream()
            .sorted()
            .forEach(at -> result.add(project(Objects.requireNonNull(rows.get(at)), stage))));
    return List.copyOf(result);
  }

  /// A read across a stage boundary witnesses the other stage's result. Only that stage needs the
  /// dependencies of its change. Stop a damaged file before expanding past its row count.
  private void extend(int stage, Set<Position> positions, int limit) {
    var pending = new ArrayDeque<>(positions);
    while (!pending.isEmpty()) {
      if (positions.size() > limit) {
        throw new IllegalArgumentException("Missing required cell records for stage " + stage);
      }
      var at = pending.removeFirst();
      if (anchors.getOrDefault(at, stage) != stage) continue;
      for (var dependency : Objects.requireNonNull(reads.get(at))) {
        if (positions.add(dependency)) pending.addLast(dependency);
      }
    }
  }

  /// A later read witnesses the proposal, with its unresolved sources. Only a receipt can turn
  /// those sources into recorded evidence.
  private PlanRow project(PlanRow row, int stage) {
    int change = anchors.getOrDefault(row.at(), stage);
    var before = stage > change ? row.after() : row.before();
    var after = stage < change ? row.before() : row.after();
    return new PlanRow(row.at(), stage, row.design(), row.intended(), row.yields(), before, after);
  }
}
