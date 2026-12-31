package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.ConversionPlan;
import org.assemblyengine.engine.plan.EngineBuild;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;

/// Choose only unambiguous stored captures. A refusal is never an empty plan.
record PlanCheck(Optional<Selected> selected) {
  /// The selected inputs and the original plan, retained for comparison before publication.
  record Selected(DigestPrefix snapshot, DigestPrefix registry, Outcome<ConversionPlan> outcome) {}

  /// Resolve the original plan on stored inputs with the normal in-memory compiler.
  static PlanCheck original(Path root, String dimension, SiteInventory inputs, Findings findings)
      throws IOException {
    var snapshots = latest(root, dimension, inputs, findings);
    var registries = captures(inputs, ".ae/registry/");
    if (snapshots.size() != 1 || registries.size() != 1) {
      findings.warn(".ae", "Plan comparison requires one unambiguous snapshot and registry.");
      return new PlanCheck(Optional.empty());
    }
    var snapshot = snapshots.getFirst();
    var registry = registries.getFirst();
    var result =
        ConversionPlan.compile(new Planner(root, EngineBuild.current()), snapshot, registry);
    if (result instanceof Outcome.Refused<ConversionPlan> refused) {
      for (var finding : refused.findings()) {
        findings.warn("site.ae", finding.code().text() + " " + finding.message());
      }
    }
    return new PlanCheck(Optional.of(new Selected(snapshot, registry, result)));
  }

  /// Prefer the latest same-dimension observation, never a filename or modification time.
  private static List<DigestPrefix> latest(
      Path root, String dimension, SiteInventory inputs, Findings findings) throws IOException {
    var store = new SnapshotStore(root);
    var result = new java.util.ArrayList<DigestPrefix>();
    long latest = Long.MIN_VALUE;
    for (String prefix : List.of(".ae/snapshots/", ".ae/manifests/")) {
      for (var id : captures(inputs, prefix)) {
        var loaded = store.loadSnapshot(id);
        if (!(loaded instanceof Outcome.Done<SnapshotLoad> done)) {
          findings.warn(prefix + id.digits() + ".json", "Unavailable stored snapshot.");
          continue;
        }
        var snapshot = done.value().snapshot();
        if (!snapshot.dimension().equals(dimension) || snapshot.tick() < latest) continue;
        if (snapshot.tick() > latest) result.clear();
        latest = snapshot.tick();
        result.add(id);
      }
    }
    if (result.size() == 1) {
      findings.warn(
          ".ae",
          "Comparison uses stored snapshot "
              + result.getFirst().digits()
              + " at tick "
              + latest
              + ". Verify that it represents the current world.");
    }
    return result;
  }

  /// Only complete digest names identify captures. Other files remain subject to the store reader.
  private static List<DigestPrefix> captures(SiteInventory inputs, String prefix) {
    return inputs.entries().stream()
        .map(ArchiveEntry::path)
        .filter(path ->
            path.startsWith(prefix)
                && path.substring(prefix.length()).matches("[0-9a-f]{64}\\.json"))
        .map(path -> new DigestPrefix(path.substring(prefix.length(), prefix.length() + 64)))
        .toList();
  }

  /// A plan result reports the original obligations, including confirmations and releases.
  JsonObject summary() {
    if (selected.isEmpty()
        || !(selected.orElseThrow().outcome() instanceof Outcome.Done<ConversionPlan> done)) {
      return new JsonObject(
          Map.of(
              "status",
              new JsonString("unavailable"),
              "writes",
              JsonNull.NULL,
              "confirmations",
              JsonNull.NULL,
              "releases",
              JsonNull.NULL,
              "disowned",
              JsonNull.NULL));
    }
    ConversionPlan plan = done.value();
    return new JsonObject(
        Map.of(
            "status",
            new JsonString(plan.blocking() ? "blocked" : "planned"),
            "writes",
            new JsonInteger(plan.writes()),
            "confirmations",
            new JsonInteger(plan.confirmations()),
            "releases",
            plan.releases(),
            "disowned",
            new JsonInteger(plan.disowned())));
  }
}
