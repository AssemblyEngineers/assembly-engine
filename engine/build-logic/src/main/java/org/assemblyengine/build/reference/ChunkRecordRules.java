package org.assemblyengine.build.reference;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.build.reference.OwnershipIndex.Chunk;
import org.assemblyengine.build.reference.OwnershipIndex.Manifest;
import org.assemblyengine.build.reference.OwnershipIndex.Record;
import org.assemblyengine.build.reference.OwnershipIndex.Role;

/// Checks decoded chunk records against the same manifest and receipt store for an entire read.
final class ChunkRecordRules {
  private static final long LAST_RECEIPT = 999_999_999_999L;

  private final Set<Integer> roles = new TreeSet<>();
  private final Set<Integer> scopedRoles = new TreeSet<>();
  private final Set<Integer> elements;
  private final Set<Long> receipts;

  ChunkRecordRules(Manifest manifest, Set<Long> receipts) {
    for (Role role : manifest.roles().values()) {
      roles.add(role.id());
      if (role.scoped()) {
        scopedRoles.add(role.id());
      }
    }
    elements = Set.copyOf(manifest.elements().values());
    this.receipts = Set.copyOf(receipts);
  }

  Set<String> violations(Chunk chunk, List<Record> records) {
    var violations = new TreeSet<String>();
    require(!records.isEmpty(), "R-INDEX-14", violations);

    Record previous = null;
    boolean needsSort = false;
    for (Record record : records) {
      require(chunk.holds(record), "R-INDEX-15", violations);
      if (previous != null) {
        int order = Record.ORDER.compare(previous, record);
        require(order < 0, "R-INDEX-16", violations);
        needsSort |= order > 0;
      }
      checkRecord(record, violations);
      previous = record;
    }

    // Even an unsorted file can break the history rules. Keep its decoded order for callers.
    checkHistory(needsSort ? records.stream().sorted(Record.ORDER).toList() : records, violations);
    return violations;
  }

  private void checkRecord(Record record, Set<String> violations) {
    require(roles.contains(record.role()), "R-INDEX-17", violations);
    require(
        elements.contains(record.element()) && elements.containsAll(record.coOwners()),
        "R-INDEX-18",
        violations);
    require(coOwnersOrdered(record), "R-INDEX-19", violations);
    require(validInterval(record), "R-INDEX-20", violations);
    require(receipts.contains(record.since()), "R-INDEX-22", violations);
    require(record.until() == 0 || receipts.contains(record.until()), "R-INDEX-23", violations);
  }

  private void checkHistory(List<Record> ordered, Set<String> violations) {
    Record previous = null;
    boolean scopedClaimSeen = false;
    for (Record record : ordered) {
      if (previous == null || !sameCell(previous, record)) {
        scopedClaimSeen = false;
      } else if (previous.role() == record.role()) {
        require(!overlap(previous, record), "R-INDEX-21", violations);
      }
      if (record.until() == 0 && scopedRoles.contains(record.role())) {
        require(!scopedClaimSeen, "R-INDEX-179", violations);
        scopedClaimSeen = true;
      }
      previous = record;
    }
  }

  private static boolean sameCell(Record first, Record second) {
    return first.x() == second.x() && first.y() == second.y() && first.z() == second.z();
  }

  // The next start gives the tightest bound on an interval's end. With equal starts the bound
  // applies in both directions, including when one of the intervals is itself invalid.
  private static boolean overlap(Record earlier, Record later) {
    return extendsPast(earlier, later.since())
        || (earlier.since() == later.since() && extendsPast(later, earlier.since()));
  }

  private static boolean extendsPast(Record record, long start) {
    return record.until() == 0 || record.until() > start;
  }

  private static boolean validInterval(Record record) {
    return record.since() >= 1
        && record.since() <= LAST_RECEIPT
        && (record.until() == 0
            || (record.until() > record.since() && record.until() <= LAST_RECEIPT));
  }

  private static boolean coOwnersOrdered(Record record) {
    int previous = record.element();
    for (int i = 0; i < record.coOwners().size(); i++) {
      int owner = record.coOwners().get(i);
      if (owner == record.element() || (i > 0 && owner <= previous)) {
        return false;
      }
      previous = owner;
    }
    return true;
  }

  private static void require(boolean holds, String id, Set<String> violations) {
    if (!holds) {
      violations.add(id);
    }
  }
}
