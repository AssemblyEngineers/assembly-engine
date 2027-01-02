package org.assemblyengine.engine.plan;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;

/// The complete checked publication state. A caller replacing a share must start from the record
/// read under the world lock, including shares of absent assemblies.
record ProtectionShares(String world, Map<String, ProtectionShare> shares) {
  /// Fix the assembly order for both the record and the geometry.
  ProtectionShares {
    new Name(world);
    var ordered = new TreeMap<String, ProtectionShare>(CodePointOrder.INSTANCE);
    shares.forEach((name, share) -> {
      if (!name.equals(share.assembly())) {
        throw new IllegalArgumentException("Wrong assembly for protections of " + name);
      }
      ordered.put(name, share);
    });
    shares = Collections.unmodifiableMap(ordered);
  }

  /// The activation input is the result of checking the current design. The old server list cannot
  /// supply the conditional protections.
  static Outcome<ProtectionShares> seed(String assembly, Outcome<Site> current) {
    return current.map(site ->
        new ProtectionShares(site.name(), Map.of(assembly, ProtectionShare.from(assembly, site))));
  }

  /// Replace just the acting assembly, retaining even absent siblings.
  ProtectionShares replace(String assembly, Site checked) {
    if (!world.equals(checked.name())) {
      throw new IllegalArgumentException("Wrong world for protections of " + assembly);
    }
    var updated = new TreeMap<>(shares);
    updated.put(assembly, ProtectionShare.from(assembly, checked));
    return new ProtectionShares(world, updated);
  }

  /// An explicit empty share counts as a publication.
  List<String> unplannedCandidates(Set<String> candidates) {
    return candidates.stream()
        .filter(name -> !shares.containsKey(name))
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  /// Only current candidates need a design check. Published protections still apply outside those
  /// bounds and after an assembly disappears.
  List<String> conflicts(
      String acting,
      String dimension,
      Position at,
      Map<String, ProtectionShare> currentCandidates) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var share : shares.values()) {
      if (!acting.equals(share.assembly()) && share.covers(dimension, at)) {
        names.add(share.assembly());
      }
    }
    for (var candidate : currentCandidates.values()) {
      if (!acting.equals(candidate.assembly()) && candidate.covers(dimension, at)) {
        names.add(candidate.assembly());
      }
    }
    return names.stream()
        .map(name ->
            "Assembly "
                + acting
                + " cannot write "
                + at
                + " in "
                + dimension
                + " protected by assembly "
                + name
                + ".")
        .toList();
  }

  /// Check the actual transaction cells. The acting share is the proposed one at plan and the
  /// committed one at recheck, even if the acting design has reverted to earlier bytes.
  void checkWrites(
      OpenedWorld acting,
      List<PlanRow> rows,
      Set<Position> writes,
      Map<String, ProtectionShare> candidates)
      throws ClaimDesign.Refusal {
    var local = candidates.getOrDefault(acting.assembly(), shares.get(acting.assembly()));
    if (local == null) {
      throw new ClaimDesign.Refusal(
          "AE4407 Missing protections for "
              + acting.assembly()
              + ". Plan assembly "
              + acting.assembly()
              + " again.");
    }
    for (var row : rows) {
      var at = Coordinates.toSync(row.at());
      // A support or unit read can precede a write to the same position.
      if (!writes.contains(at) || row.before().equals(row.after())) continue;
      var conflicts = conflicts(acting.assembly(), acting.dimension(), at, candidates);
      if (!conflicts.isEmpty()) {
        throw new ClaimDesign.Refusal("AE4407 " + String.join(" ", conflicts));
      }
      if (local.blocksWrite(acting.dimension(), row)) {
        throw new ClaimDesign.Refusal(
            "AE4407 "
                + acting.assembly()
                + " protects "
                + at
                + ". Plan assembly "
                + acting.assembly()
                + " again.");
      }
    }
  }

  /// The server cannot identify elements, so only unconditional boxes belong here.
  ProtectionsFile.Content serverList() {
    var boxes = new ProtectionBoxes();
    for (var share : shares.values()) {
      for (var guard : share.protections()) {
        if (guard.unconditional()) boxes.add(share.dimension(), guard.box());
      }
      share.previous().forEach(boxes::add);
    }
    return new ProtectionsFile.Content(world, boxes.ordered());
  }

  /// The preview binds the entire publication, even when other changes leave the uncovered cells
  /// unchanged.
  record Removal(
      String assembly, Fingerprint record, List<Box> lostServer, List<Box> lostPlanning) {
    Removal {
      lostServer = List.copyOf(lostServer);
      lostPlanning = List.copyOf(lostPlanning);
    }
  }

  /// A conditional box can still protect a foreign write after server coverage is lost.
  Reading<Removal> previewRemoval(String assembly, Set<String> present) {
    if (present.contains(assembly)) {
      return new Reading.Refused<>(
          new Refusal(Cause.INVALID, "Assembly " + assembly + " still exists."));
    }
    var removed = shares.get(assembly);
    if (removed == null) {
      return new Reading.Refused<>(
          new Refusal(Cause.MISSING, "No recorded protections for " + assembly + "."));
    }
    var remainingServer = new ProtectionBoxes();
    var remainingPlanning = new ProtectionBoxes();
    for (var share : shares.values()) {
      if (share.equals(removed)) continue;
      for (var guard : share.protections()) {
        remainingPlanning.add(share.dimension(), guard.box());
        if (guard.unconditional()) remainingServer.add(share.dimension(), guard.box());
      }
      share.previous().forEach(remainingPlanning::add);
      share.previous().forEach(remainingServer::add);
    }
    var lostServer = new ProtectionBoxes();
    var lostPlanning = new ProtectionBoxes();
    for (var guard : removed.protections()) {
      lostPlanning.addUncovered(removed.dimension(), guard.box(), remainingPlanning);
      if (guard.unconditional()) {
        lostServer.addUncovered(removed.dimension(), guard.box(), remainingServer);
      }
    }
    for (var box : removed.previous()) {
      lostPlanning.addUncovered(box, remainingPlanning);
      lostServer.addUncovered(box, remainingServer);
    }
    return new Reading.Accepted<>(
        new Removal(
            assembly,
            Fingerprint.of(ProtectionShareFile.write(this)),
            lostServer.ordered(),
            lostPlanning.ordered()));
  }

  /// Require the exact name and a fresh preview against the current assembly inventory.
  Reading<ProtectionShares> remove(Removal preview, String confirmed, Set<String> present) {
    if (!preview.assembly().equals(confirmed)) {
      return new Reading.Refused<>(
          new Refusal(
              Cause.NAME_MISMATCH, "Confirm removal by naming " + preview.assembly() + "."));
    }
    var checked = previewRemoval(confirmed, present);
    if (checked instanceof Reading.Refused<Removal> refused) {
      return new Reading.Refused<>(refused.refusal());
    }
    if (!checked.equals(new Reading.Accepted<>(preview))) {
      return new Reading.Refused<>(
          new Refusal(Cause.FINGERPRINT_MISMATCH, "Preview removal of " + confirmed + " again."));
    }
    return new Reading.Accepted<>(without(confirmed));
  }

  /// Recovery checks the exact change against the surviving old record.
  ProtectionShares without(String assembly) {
    var updated = new TreeMap<>(shares);
    updated.remove(assembly);
    return new ProtectionShares(world, updated);
  }
}
