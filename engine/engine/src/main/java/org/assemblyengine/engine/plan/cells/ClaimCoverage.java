package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.space.Position;

/// The foreign design evidence needed at an affected footprint. The caller supplies the union of
/// new and previous positions, including hidden claims, units and supports, under the world lock.
/// Applied evidence is read independently by position.
final class ClaimCoverage {
  private final Map<Position, List<DesignClaims.Checked>> setters = new TreeMap<>();
  private final Map<Position, List<Position>> dependents = new TreeMap<>();

  private ClaimCoverage() {}

  /// A candidate alone is allowed to trigger a design capture and lowering.
  @FunctionalInterface
  interface Reader {
    /// Supply the checked inputs for this assembly, including the saved solution verdict.
    ClaimDesign read(OpenedWorld view) throws IOException;
  }

  /// Start each check from disk, including when the preceding check found no contributors.
  static SortedMap<Position, List<Contribution>> read(
      Path root, String acting, Set<Position> touched, DigestPrefix snapshot, DigestPrefix registry)
      throws IOException {
    return read(
        OpenedWorld.readAll(root),
        acting,
        touched,
        view -> Planner.readClaimDesign(view, snapshot, registry));
  }

  /// Read only candidates, then discard the headers and all unrelated design evidence.
  static SortedMap<Position, List<Contribution>> read(
      List<OpenedWorld> views, String acting, Set<Position> touched, Reader reader)
      throws IOException {
    var selected =
        views.stream()
            .filter(view -> view.assembly().equals(acting))
            .findFirst()
            .orElseThrow(() -> new Refusal("AE4407 Missing assembly " + acting + "."));
    if (!selected.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new Refusal("AE4407 Expected shared_claims in .ae-world/format.json.");
    }
    return new ClaimCoverage().project(header(selected), views, touched, reader);
  }

  /// Each new position may admit an assembly skipped in an earlier pass. Retain the complete
  /// candidate until the footprint closes so an earlier assembly can also supply contenders.
  private SortedMap<Position, List<Contribution>> project(
      Headers.Assembly local, List<OpenedWorld> views, Set<Position> touched, Reader reader)
      throws IOException {
    var rows = new TreeMap<Position, List<Contribution>>();
    var pending = new TreeSet<>(touched);
    var seen = new TreeSet<>(touched);
    var unchecked = new ArrayList<>(views);
    while (!pending.isEmpty()) {
      var cells = new CellTree(List.copyOf(pending));
      var candidates = unchecked.iterator();
      while (candidates.hasNext()) {
        var view = candidates.next();
        if (!ClaimCandidates.includes(local, header(view), cells)) continue;
        candidates.remove();
        index(CellPlanner.claims(view, reader.read(view)));
      }
      var next = new TreeSet<Position>();
      for (var at : pending) {
        next.addAll(dependents.getOrDefault(at, List.of()));
        for (var setter : setters.getOrDefault(at, List.of())) {
          var claim = setter.relevant();
          rows.computeIfAbsent(at, _ -> new ArrayList<>()).add(claim);
          next.addAll(claim.unit());
          next.addAll(claim.supports());
        }
      }
      next.removeAll(seen);
      seen.addAll(next);
      pending = next;
    }
    rows.replaceAll((_, claims) ->
        claims.stream()
            .sorted(Comparator.comparing(claim -> claim.setter().name(), CodePointOrder.INSTANCE))
            .toList());
    return Collections.unmodifiableSortedMap(rows);
  }

  /// A support lookup first discovers the dependent position, then visits all of its setters.
  private void index(Map<Position, List<DesignClaims.Checked>> claims) {
    claims.forEach((at, contributions) -> {
      setters.computeIfAbsent(at, _ -> new ArrayList<>()).addAll(contributions);
      for (var checked : contributions) {
        for (var support : checked.claim().supports()) {
          dependents.computeIfAbsent(support, _ -> new ArrayList<>()).add(at);
        }
      }
    });
  }

  private static Headers.Assembly header(OpenedWorld view) {
    return new Headers.Assembly(view.assembly(), view.dimension(), view.bounds());
  }
}
