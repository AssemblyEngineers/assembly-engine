package org.assemblyengine.engine.plan.cells;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.extension.api.space.Position;

/// Compare the checked stage-zero footprint with the replayed states, including empty lookups.
final class ClaimPreflight {
  private ClaimPreflight() {}

  /// Compare every recorded lookup before looking for new claims outside the reviewed positions.
  static void check(List<PlanRow> rows, List<String> releases, Map<Position, State> current)
      throws Refusal {
    var footprint = new TreeSet<Position>();
    for (var row : rows) {
      if (row.stage() != 0) throw new Refusal("AE4407 Expected stage zero at " + row.at() + ".");
      if (!row.before().equals(Optional.ofNullable(current.get(row.at())))) {
        throw changed(row.at(), "Claim evidence changed");
      }
      footprint.add(row.at());
    }
    var released = Set.copyOf(releases);
    for (var entry : current.entrySet()) {
      var at = entry.getKey();
      if (footprint.contains(at)) continue;
      var state = entry.getValue();
      checkRelease(at, state, released);
      // A new dependent can reach a checked support from outside the recorded footprint.
      for (var claim : state.claims()) {
        for (var support : claim.supports()) {
          if (footprint.contains(support)) {
            throw changed(at, "New dependent " + claim.setter().name() + " uses " + support);
          }
        }
      }
    }
  }

  /// Earlier states have no contribution list. A surviving unit can link an otherwise empty lookup
  /// to an earlier dependent through the request's recorded supports.
  static void checkEarlier(List<PlanRow> rows, EarlierClaims earlier) throws Refusal {
    var linked = new TreeSet<Position>();
    for (var row : rows) earlier.extend(row.at(), linked);
    for (var row : rows) linked.remove(row.at());
    if (!linked.isEmpty()) throw changed(linked.first(), "Earlier dependency changed");
  }

  /// Exact equality inside the footprint proves both directions there. Outside it, even a hidden
  /// clear or an earlier co-owner would be an unreviewed addition to the release.
  private static void checkRelease(Position at, State state, Set<String> released) throws Refusal {
    for (var claim : state.claims()) checkName(at, claim.setter().name(), released);
    var result = state.result();
    if (result.owner().isPresent()) checkName(at, result.owner().orElseThrow().element(), released);
    for (var name : result.coOwners()) checkName(at, name, released);
  }

  private static void checkName(Position at, String name, Set<String> released) throws Refusal {
    if (released.contains(name)) throw changed(at, "Release of " + name + " has an extra claim");
  }

  private static Refusal changed(Position at, String reason) {
    return new Refusal("AE4406 " + reason + " at " + at + ". Plan again.");
  }
}
