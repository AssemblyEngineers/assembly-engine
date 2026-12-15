package org.assemblyengine.engine.receipt;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.RestorationComparison;
import org.assemblyengine.engine.core.RestorationComparison.At;
import org.assemblyengine.engine.core.RestorationComparison.Compared;
import org.assemblyengine.engine.core.RestorationComparison.Query;
import org.assemblyengine.engine.core.RestorationComparison.Reason;
import org.assemblyengine.engine.core.RestorationComparison.Unavailable;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Judges the saved evidence of a reversal without loading its plan or consulting the server.
public final class RollbackComparison {
  // Sent and left positions share one budget, sized for a full transaction.
  private static final int MAX_POSITIONS = 2_000_000;
  private static final long COLUMN_CELLS = Coordinates.CHUNK_SIZE * Coordinates.CHUNK_SIZE;

  private final ReceiptStore receipts;
  private final SnapshotStore snapshots;

  /// Uses the receipt and snapshot stores of the same site.
  public RollbackComparison(Path site) {
    receipts = new ReceiptStore(site);
    snapshots = new SnapshotStore(site);
  }

  /// A comparison is reported only after every requested reversal and every sent position has
  /// supplied usable evidence.
  public RestorationComparison compare(Query query) {
    try {
      Evidence evidence = evidence(query);
      SnapshotTiles snapshot = snapshot(query.snapshot());
      if (snapshot.tick() < evidence.latestFinish()) {
        throw new Refused(Reason.EARLY);
      }

      var comparison = new Cells(snapshot, evidence.positions());
      for (Reversal reversal : evidence.reversals()) {
        compare(reversal, comparison);
      }
      return comparison.result();
    } catch (Refused refused) {
      return new Unavailable(refused.reason);
    } catch (EngineIoException | UncheckedIOException unreadable) {
      return new Unavailable(Reason.UNREADABLE);
    } catch (EngineFault fault) {
      // The receipt store normally treats a file changing mid-read as an engine fault. Here it
      // invalidates the evidence under review.
      return switch (fault.invariant()) {
        case "receipt-request-unchanged-since-read",
            "receipt-request-was-read-valid",
            "receipt-was-read-valid" ->
            new Unavailable(Reason.RECEIPTS);
        default -> throw fault;
      };
    }
  }

  /// A reversal identified in the checked store, with no finish tick when it sent nothing.
  private record Reversal(
      StoredReceipt receipt, StoredReceipt.Kind.Rollback kind, OptionalLong finished) {}

  /// The selected reversals and the tick at or after which all of them finished.
  private record Evidence(List<Reversal> reversals, long latestFinish, int positions) {
    private Evidence {
      reversals = List.copyOf(reversals);
    }
  }

  /// Resolves the exact claims in execution order and bounds their total work before comparison.
  private Evidence evidence(Query query) throws EngineIoException {
    // The checked store verifies that the reversed units and their writes are exactly the
    // original apply's units and expectations, except for the recorded left units.
    if (!(receipts.checked() instanceof Outcome.Done<List<StoredReceipt>>(var checked))) {
      throw new Refused(Reason.RECEIPTS);
    }
    var selected = new ArrayList<Reversal>();
    long positions = 0;
    long previousId = 0;
    long latestFinish = 0;
    for (RestorationComparison.Receipt claim : query.receipts()) {
      Reversal reversal = reversal(query, claim, checked);
      StoredReceipt receipt = reversal.receipt();
      if (receipt.number() <= previousId) {
        throw new Refused(Reason.RECEIPTS);
      }
      previousId = receipt.number();
      positions += receipt.request().cellCount() + reversal.kind().left().size();
      if (positions > MAX_POSITIONS) {
        throw new Refused(Reason.LIMIT);
      }

      latestFinish = Math.max(latestFinish, reversal.finished().orElse(0));
      selected.add(reversal);
    }

    // Reversals for a site are serialized. A later sent reversal bounds the completion of
    // earlier index-only reversals, but an index-only tail supplies no such tick.
    if (selected.getLast().finished().isEmpty()) {
      throw new Refused(Reason.EARLY);
    }
    return new Evidence(selected, latestFinish, (int) positions);
  }

  /// Binds a claim to the completed rollback and the apply it undid on that same server.
  private static Reversal reversal(
      Query query, RestorationComparison.Receipt claim, List<StoredReceipt> checked) {
    StoredReceipt receipt = named(checked, claim.id());
    StoredReceipt applied = named(checked, claim.rollsBack());
    if (!(receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback)
        || !rollback.rollsBack().equals(applied.id())
        || !(receipt.status() instanceof StoredReceipt.Status.Done)
        || !(applied.kind() instanceof StoredReceipt.Kind.Apply)
        || !(applied.status() instanceof StoredReceipt.Status.RolledBack)) {
      throw new Refused(Reason.RECEIPTS);
    }
    if (!completedFor(query, receipt)
        || !completedFor(query, applied)
        || !claim.request().equals(fingerprint(receipt))) {
      throw new Refused(Reason.RECEIPTS);
    }
    OptionalLong appliedTick = finishTick(applied);
    OptionalLong reversedTick = finishTick(receipt);
    if (reversedTick.isPresent() && reversedTick.getAsLong() < appliedTick.orElse(0)) {
      throw new Refused(Reason.EARLY);
    }
    return new Reversal(receipt, rollback, reversedTick);
  }

  /// The checked store has already verified that receipt numbers are consecutive from one.
  private static StoredReceipt named(List<StoredReceipt> checked, String id) {
    long number = Long.parseLong(id.substring(2));
    if (number < 1 || number > checked.size()) {
      throw new Refused(Reason.RECEIPTS);
    }
    return checked.get((int) number - 1);
  }

  /// The ownership change is recorded separately from a transaction's completed state.
  private static boolean completedFor(Query query, StoredReceipt receipt) {
    return receipt.planId().equals(query.planId())
        && receipt.server().equals(query.server())
        && receipt.indexAfter().isPresent();
  }

  private static Optional<String> fingerprint(StoredReceipt receipt) {
    return receipt.indexOnly() ? Optional.empty() : Optional.of(receipt.requestFingerprint());
  }

  /// A result without its accepted request fingerprint cannot attest to those exact bytes.
  private static OptionalLong finishTick(StoredReceipt receipt) {
    if (receipt.indexOnly()) {
      return OptionalLong.empty();
    }
    Optional<TransactionState> result =
        switch (receipt.status()) {
          case StoredReceipt.Status.Done done -> done.result();
          case StoredReceipt.Status.RolledBack rolledBack -> rolledBack.result();
          case StoredReceipt.Status.Prepared _,
              StoredReceipt.Status.Failed _,
              StoredReceipt.Status.FailedUnanswered _ ->
              throw new Refused(Reason.RECEIPTS);
        };
    TransactionState state = result.orElseThrow(() -> new Refused(Reason.RECEIPTS));
    if (state.purpose() != Purpose.PLAN
        || !state.request().records(receipt.requestFingerprint())
        || !(state.progress() instanceof Progress.Done done)) {
      throw new Refused(Reason.RECEIPTS);
    }
    return OptionalLong.of(done.finishedTick());
  }

  /// Resolves the full digest across both stores, with no preference for either format.
  private SnapshotTiles snapshot(String digest) throws EngineIoException {
    return switch (snapshots.loadSnapshot(new DigestPrefix(digest))) {
      case Outcome.Done<SnapshotLoad>(var load) -> load.snapshot();
      case Outcome.Refused<SnapshotLoad> refused ->
          throw new Refused(
              refused.findings().stream().anyMatch(finding -> finding.cause() == Cause.OVERLAP)
                  ? Reason.OVERLAP
                  : Reason.SNAPSHOT);
    };
  }

  /// Streams one reversal using its own recorded masks, keeping the cells it left out of reads.
  private void compare(Reversal reversal, Cells comparison) throws EngineIoException {
    StoredReceipt receipt = reversal.receipt();
    switch (receipt.request()) {
      case StoredReceipt.Request.Unsent unsent -> comparison.dimension(unsent.dimension());
      case StoredReceipt.Request.Sent _ -> {
        // Both walks use the same fingerprint-checked bytes. The first supplies the masks
        // without retaining the decoded cells of a potentially large request.
        var source = receipts.cells(receipt);
        var request = source.walk(_ -> {});
        if (request.purpose() != Purpose.PLAN) {
          throw new Refused(Reason.RECEIPTS);
        }
        comparison.dimension(request.dimension());
        var equality = new Equality(request.masks());
        source.walk(cell -> comparison.write(cell, equality));
      }
    }

    for (var cell : reversal.kind().left()) {
      comparison.left(new Position(cell.x(), cell.y(), cell.z()));
    }
  }

  /// Holds claims compactly until they can be checked for overlap. Examples are chosen while
  /// visiting requests in execution order and are independent of the order of the overlap check.
  private static final class Cells {
    private final SnapshotTiles snapshot;
    private final SnapshotView view;
    private final List<Position> positions;
    private final List<At> examples = new ArrayList<>();
    private long different;
    private long left;
    private boolean uncovered;

    /// View offsets have to represent the entire height of a column in signed long arithmetic.
    private Cells(SnapshotTiles snapshot, int positions) {
      if (snapshot.height() > Long.MAX_VALUE / COLUMN_CELLS
          || snapshot.minY() > Long.MAX_VALUE - (snapshot.height() - 1)) {
        throw new Refused(Reason.LIMIT);
      }
      this.snapshot = snapshot;
      view = WorldFaults.view(snapshot);
      this.positions = new ArrayList<>(positions);
    }

    private void dimension(String dimension) {
      if (!snapshot.dimension().equals(dimension)) {
        throw new Refused(Reason.DIMENSION);
      }
    }

    /// Every claimed position must fit the output coordinates.
    private void claim(Position at) {
      if (at.x() != (int) at.x() || at.y() != (int) at.y() || at.z() != (int) at.z()) {
        throw new Refused(Reason.LIMIT);
      }
      positions.add(at);
    }

    private void left(Position at) {
      claim(at);
      left++;
    }

    /// Accounts for unknown cells separately so a difference cannot hide incomplete coverage.
    private void write(Cell cell, Equality equality) {
      Position at = Coordinates.fromSync(cell.at());
      claim(at);
      Optional<Content> held = view.read(at);
      if (held.isEmpty()) {
        uncovered = true;
      } else if (!ContentEquality.equal(equality, state(held.get()), state(cell.write()))) {
        different++;
        if (examples.size() < Compared.MAX_EXAMPLES) {
          examples.add(new At((int) at.x(), (int) at.y(), (int) at.z()));
        }
      }
    }

    /// Refuses duplicate claims even when the snapshot gives the same content for all of them.
    private void checkOverlap() {
      positions.sort(Coordinates.BOTTOM_UP);
      for (int i = 1; i < positions.size(); i++) {
        if (positions.get(i).equals(positions.get(i - 1))) {
          throw new Refused(Reason.OVERLAP);
        }
      }
    }

    /// Publishes the counts only for distinct positions and complete coverage.
    private Compared result() {
      checkOverlap();
      if (uncovered) {
        throw new Refused(Reason.COVERAGE);
      }
      return new Compared(
          snapshot.dimension(),
          snapshot.tick(),
          positions.size() - left,
          different,
          left,
          examples);
    }
  }

  /// Keeps block entity data outside a comparison of block states.
  private static Content state(Content content) {
    return content instanceof Content.Plain
        ? content
        : new Content.Plain(content.block(), content.properties());
  }

  /// Ends a read that cannot yield a complete result, including during a streamed request.
  private static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final Reason reason;

    private Refused(Reason reason) {
      this.reason = reason;
    }
  }
}
