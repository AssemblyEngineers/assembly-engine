package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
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
    var cells = new CellTree(List.copyOf(touched));
    var rows = new TreeMap<Position, List<Contribution>>();
    var local = header(selected);
    for (var view : views) {
      if (!ClaimCandidates.includes(local, header(view), cells)) continue;
      var design = reader.read(view);
      var claims = CellPlanner.claims(view, design, touched);
      claims.forEach((at, claim) -> rows.computeIfAbsent(at, _ -> new ArrayList<>()).addAll(claim));
    }
    rows.replaceAll((_, claims) ->
        claims.stream()
            .sorted(Comparator.comparing(claim -> claim.setter().name(), CodePointOrder.INSTANCE))
            .toList());
    return Collections.unmodifiableSortedMap(rows);
  }

  private static Headers.Assembly header(OpenedWorld view) {
    return new Headers.Assembly(view.assembly(), view.dimension(), view.bounds());
  }
}
