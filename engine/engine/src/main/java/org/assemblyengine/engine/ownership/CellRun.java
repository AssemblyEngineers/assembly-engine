package org.assemblyengine.engine.ownership;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.ownership.OwnershipHistory.Expected;
import org.assemblyengine.engine.ownership.OwnershipHistory.MergeEvidence;
import org.assemblyengine.engine.ownership.OwnershipHistory.Written;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.jspecify.annotations.Nullable;

/// The unbroken ownership of one cell up to now, whatever elements and roles held it, and what the
/// cell held before it began.
///
/// The run ends where no record was: the cell was then nobody's, and what stood there was not the
/// design's. It also starts anew at a write or an adoption that found something other than what the
/// one before it left.
final class CellRun {
  private static final Equality EXACT = new Equality(Map.of());

  private CellRun() {}

  /// What the first write of a run found, and the last write of it, whose content the cell has to
  /// hold still for the run to say anything about it.
  record Start(Content first, Written last) {}

  /// The start of the run of a cell, or empty when the receipts do not account for every record of
  /// the run, or the run begins with an adoption.
  ///
  /// @param records every record of the cell, of which one at least is live
  static Optional<Start> of(List<IndexRecord> records, OwnershipHistory history)
      throws EngineIoException {
    var receipts = new LinkedHashMap<Long, List<IndexRecord>>();
    for (IndexRecord record : unbroken(records)) {
      receipts.computeIfAbsent(record.since(), _ -> new ArrayList<>()).add(record);
    }

    Content left = null;
    Content first = null;
    Written last = null;
    Equality masks = EXACT;
    boolean adopted = false;
    for (List<IndexRecord> merged : receipts.values()) {
      var evidence = evidence(merged, history);
      if (evidence.isEmpty()) return Optional.empty();
      Expected done = evidence.orElseThrow().content();
      // A release that only carried the shares on neither wrote nor adopted.
      if (done == null) continue;

      Content found = found(done, merged.getFirst(), history);
      if (left == null || !ContentEquality.equal(masks, found, left)) {
        first = found;
        adopted = !(done instanceof Written);
        masks = EXACT;
      }
      left = done.content();
      if (done instanceof Written written) {
        last = written;
        masks = written.equality();
      }
    }
    return first == null || last == null || adopted
        ? Optional.empty()
        : Optional.of(new Start(first, last));
  }

  /// A write says what it found. An adoption found the block it adopted.
  private static Content found(Expected done, IndexRecord record, OwnershipHistory history) {
    return done instanceof Written written
        ? history.found(written.source(), record.position())
        : done.content();
  }

  /// The records of the run: those of the cell that were still owned, without a gap, when a later
  /// one of them began, in the order of their receipts.
  private static List<IndexRecord> unbroken(List<IndexRecord> records) {
    var ordered = records.stream().sorted(Comparator.comparingLong(IndexRecord::since)).toList();
    int start = 0;
    long owned = 0;
    for (int at = 0; at < ordered.size(); at++) {
      IndexRecord record = ordered.get(at);
      if (record.since() > owned) start = at;
      owned = Math.max(owned, record.isLive() ? Long.MAX_VALUE : record.until());
    }
    return ordered.subList(start, ordered.size());
  }

  /// What one receipt did at the cell, or nothing for a share it only carried on.
  private record Merged(@Nullable Expected content) {}

  /// The records that date from one receipt, one for each role, share its write or adoption. Empty
  /// when the history refuses one of them.
  private static Optional<Merged> evidence(List<IndexRecord> merged, OwnershipHistory history)
      throws EngineIoException {
    Expected adoption = null;
    for (IndexRecord record : merged) {
      if (!(history.merge(record) instanceof Outcome.Done<MergeEvidence>(var evidence))) {
        return Optional.empty();
      }
      if (evidence instanceof Written written) return Optional.of(new Merged(written));
      if (evidence instanceof Expected confirmed) adoption = confirmed;
    }
    return Optional.of(new Merged(adoption));
  }
}
