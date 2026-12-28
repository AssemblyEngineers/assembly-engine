package org.assemblyengine.engine.ownership;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Position;

/// Proves ownership for a later comparison of the air restored by a rollback. This evidence is
/// optional: an unavailable plan cannot prevent undoing a transaction from its receipt alone.
public final class RestoredWater {
  private RestoredWater() {}

  /// The positions where the unmerge restores an earlier owner's air under an opted-in role.
  public static Set<Position> positions(
      Path site,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      IndexView view,
      StoredReceipt applied,
      String dimension,
      Set<Position> written) {
    Set<Integer> roles = view.runningWaterRoles();
    if (roles.isEmpty() || written.isEmpty()) return Set.of();
    var candidates = candidates(view, applied.number(), written, roles);
    if (candidates.isEmpty()) return Set.of();
    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var history = new OwnershipHistory(site, store, view, byNumber, dimension);
    var plans = new LinkedHashMap<Long, ReceiptPlan>();
    var checked = new LinkedHashSet<Long>();
    var restored = new LinkedHashSet<Position>();
    try {
      for (var entry : history.established(candidates).entrySet()) {
        IndexRecord record = entry.getKey();
        var evidence = entry.getValue();
        if (!evidence.content().equals(WriteCell.AIR)) continue;
        var source = evidence.source();
        if (checked.add(source.number())) {
          plan(site, store, source).ifPresent(plan -> plans.put(source.number(), plan));
        }
        var plan = plans.get(source.number());
        if (plan != null && owns(view, record, plan)) restored.add(record.position());
      }
    } catch (EngineIoException unavailable) {
      return Set.of();
    }
    return restored;
  }

  /// A scoped claim that survives the undo hides all other shares of the same cell.
  private static List<IndexRecord> candidates(
      IndexView view, long number, Set<Position> written, Set<Integer> roles) {
    var scoped = view.scopedRoles();
    var candidates = new ArrayList<IndexRecord>();
    for (List<IndexRecord> chunk : view.chunks().values()) {
      var surviving = new ArrayList<IndexRecord>();
      for (IndexRecord record : chunk) {
        if (record.since() < number
            && (record.isLive() || record.until() == number)
            && written.contains(record.position())) {
          surviving.add(record.withUntil(0));
        }
      }
      var claims = ScopedClaims.in(surviving, scoped);
      for (IndexRecord record : surviving) {
        if (roles.contains(record.role()) && !claims.retains(record)) candidates.add(record);
      }
    }
    return candidates;
  }

  /// Match the earlier plan's exact stage to its receipt before using its role.
  private static Optional<ReceiptPlan> plan(Path site, ReceiptStore store, StoredReceipt source)
      throws EngineIoException {
    return PlanReader.read(site, source.planId())
            instanceof Reading.Accepted<PlanReading.Accepted>(var plan)
        ? ReceiptPlan.match(store, source, plan)
        : Optional.empty();
  }

  /// Both the archived plan and the current role table must attest to the same primary owner.
  private static boolean owns(IndexView view, IndexRecord record, ReceiptPlan plan) {
    PlanCell.Owner owner = plan.request().cells().owners().get(record.position());
    if (owner == null || !owner.role().runningWater()) return false;
    var role = view.manifest().roles().get(owner.role().name());
    return role != null
        && role.id() == record.role()
        && Integer.valueOf(record.element())
            .equals(view.manifest().elements().get(owner.element()));
  }
}
