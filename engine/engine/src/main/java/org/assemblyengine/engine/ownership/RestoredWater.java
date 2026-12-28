package org.assemblyengine.engine.ownership;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.directory.PlanReader;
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
    try {
      return history.restoredAir(candidates, id -> PlanReader.read(site, id));
    } catch (EngineIoException unavailable) {
      return Set.of();
    }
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
}
