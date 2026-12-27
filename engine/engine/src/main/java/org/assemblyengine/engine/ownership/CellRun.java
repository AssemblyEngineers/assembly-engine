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
/// The run ends where no record was, since the cell was then nobody's. It also starts anew at a
/// write or an adoption that found something other than what the one before it left. A gap does not
/// show that anything else stood there: a release that wrote nothing, or the first stage of a
/// staged plan, leaves the design's block in a cell that no element owns, and that block is not the
/// ground.
final class CellRun {
  private static final Equality EXACT = new Equality(Map.of());

  private CellRun() {}

  /// What the first write of a run found, and the last write of it, whose content the cell has to
  /// hold still for the run to say anything about it.
  record Start(Content first, Written last) {}

  /// The start of the run of a cell, or empty when the receipts do not account for every record of
  /// the run, the run begins with an adoption, or it begins after a gap with a block that the
  /// design put there.
  ///
  /// @param records every record of the cell, of which one at least is live
  static Optional<Start> of(List<IndexRecord> records, OwnershipHistory history)
      throws EngineIoException {
    var ordered = records.stream().sorted(Comparator.comparingLong(IndexRecord::since)).toList();
    int start = lastRun(ordered);
    var run = follow(ordered.subList(start, ordered.size()), history).orElse(null);
    if (run == null || run.last() == null || run.adopted()) return Optional.empty();
    if (start > 0 && !run.restarted() && designs(ordered.subList(0, start), run.first(), history)) {
      return Optional.empty();
    }
    return Optional.of(new Start(run.first(), run.last()));
  }

  /// Whether the block that a run found after a gap is one that the design put there. The run
  /// before the gap put it there where it left the block and had found another. Where it had found
  /// the same one, as an element that gave the ground back did, the run before that one decides. A
  /// run that cannot be followed counts as one that put it there, since nothing then shows that the
  /// block is not the design's.
  private static boolean designs(List<IndexRecord> earlier, Content found, OwnershipHistory history)
      throws EngineIoException {
    List<IndexRecord> left = earlier;
    while (!left.isEmpty()) {
      int start = lastRun(left);
      var before = follow(left.subList(start, left.size()), history).orElse(null);
      if (before == null) return true;
      if (!ContentEquality.equal(before.masks(), found, before.left())) return false;
      if (!ContentEquality.equal(before.masks(), found, before.first())) return true;
      if (before.restarted()) return false;
      left = left.subList(0, start);
    }
    return false;
  }

  /// A run as far as its writes and adoptions go.
  ///
  /// @param first what the write or adoption that the run starts with found
  /// @param left what the last one left, compared under `masks`
  /// @param last the last write, or null in a run of adoptions alone
  /// @param adopted whether the run starts with an adoption
  /// @param restarted whether the run starts later than its records do, at a block that somebody
  ///   set
  private record Run(
      Content first,
      Content left,
      Equality masks,
      @Nullable Written last,
      boolean adopted,
      boolean restarted) {}

  /// The run that the records make, or empty when the receipts do not account for all of them.
  private static Optional<Run> follow(List<IndexRecord> records, OwnershipHistory history)
      throws EngineIoException {
    var receipts = new LinkedHashMap<Long, List<IndexRecord>>();
    for (IndexRecord record : records) {
      receipts.computeIfAbsent(record.since(), _ -> new ArrayList<>()).add(record);
    }

    Content left = null;
    Content first = null;
    Written last = null;
    Equality masks = EXACT;
    boolean adopted = false;
    boolean restarted = false;
    for (List<IndexRecord> merged : receipts.values()) {
      var evidence = evidence(merged, history);
      if (evidence.isEmpty()) return Optional.empty();
      Expected done = evidence.orElseThrow().content();
      // A release that only carried the shares on neither wrote nor adopted.
      if (done == null) continue;

      Content found = found(done, merged.getFirst(), history);
      if (left == null || !ContentEquality.equal(masks, found, left)) {
        restarted = left != null;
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
    return first == null || left == null
        ? Optional.empty()
        : Optional.of(new Run(first, left, masks, last, adopted, restarted));
  }

  /// A write says what it found. An adoption found the block it adopted.
  private static Content found(Expected done, IndexRecord record, OwnershipHistory history) {
    return done instanceof Written written
        ? history.found(written.source(), record.position())
        : done.content();
  }

  /// Where the last run of the records begins, which are in the order of their receipts: each
  /// record from there on began while an earlier one of them still owned the cell, or as it ended.
  private static int lastRun(List<IndexRecord> ordered) {
    int start = 0;
    long owned = 0;
    for (int at = 0; at < ordered.size(); at++) {
      IndexRecord record = ordered.get(at);
      if (record.since() > owned) start = at;
      owned = Math.max(owned, record.isLive() ? Long.MAX_VALUE : record.until());
    }
    return start;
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
