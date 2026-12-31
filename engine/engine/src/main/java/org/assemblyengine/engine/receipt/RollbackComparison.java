package org.assemblyengine.engine.receipt;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.assemblyengine.engine.editor.RestorationComparison.At;
import org.assemblyengine.engine.editor.RestorationComparison.Compared;
import org.assemblyengine.engine.editor.RestorationComparison.Query;
import org.assemblyengine.engine.editor.RestorationComparison.Reason;
import org.assemblyengine.engine.editor.RestorationComparison.Unavailable;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.ReceiptStore.ReversalHeader;
import org.assemblyengine.engine.receipt.ReceiptStore.ReversalPair;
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

  /// Compares only the selected world's receipt and snapshot evidence.
  public RollbackComparison(WorldView layout) {
    receipts = new ReceiptStore(layout);
    snapshots = new SnapshotStore(layout);
  }

  /// Compares sent writes with one saved sample. The latest sent reversal's finish tick is a lower
  /// bound on the sample tick. If no reversal sent a request, the counts describe only recorded
  /// left positions and zero observed cells.
  public RestorationComparison compare(Query query) {
    return compare(query, MAX_POSITIONS);
  }

  /// Applies the same position budget to sent cells and positions left alone across all claims.
  RestorationComparison compare(Query query, int maxPositions) {
    try {
      Evidence evidence = evidence(query, maxPositions);
      SnapshotTiles snapshot = snapshot(query.snapshot());
      if (snapshot.tick() < evidence.earliestSnapshotTick()) {
        throw new Refused(Reason.EARLY);
      }

      var comparison = new Cells(snapshot, evidence.positions());
      for (Reversal reversal : evidence.reversals()) {
        compare(reversal, comparison);
      }
      return comparison.result();
    } catch (Refused refused) {
      return new Unavailable(refused.reason);
    } catch (Abort invalidReceipt) {
      return new Unavailable(Reason.RECEIPTS);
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

  /// A checked reversal, with no request header or finish tick when it sent nothing.
  private record Reversal(
      StoredReceipt receipt,
      StoredReceipt.Kind.Rollback kind,
      OptionalLong finished,
      Optional<ReversalHeader> header) {
    private long positions() {
      return receipt.request().cellCount() + kind.left().size();
    }
  }

  /// The selected reversals and the minimum snapshot tick for their sent transactions.
  private record Evidence(List<Reversal> reversals, long earliestSnapshotTick, int positions) {
    private Evidence {
      reversals = List.copyOf(reversals);
    }
  }

  /// Resolves the exact claims in execution order and bounds their total work before comparison.
  private Evidence evidence(Query query, int maxPositions) throws EngineIoException {
    RollbackReceiptScope scope = receipts.reversalScope(query.receipts());
    var selected = new ArrayList<Reversal>();
    long positions = 0;
    long previousId = 0;
    // Snapshot ticks are nonnegative. Reversals without a transaction leave the bound unchanged.
    long earliestSnapshotTick = 0;
    for (RestorationComparison.Receipt claim : query.receipts()) {
      ReversalPair pair = receipts.readReversalPair(scope, claim);
      long number = pair.reversal().number();
      if (number <= previousId) {
        throw new Refused(Reason.RECEIPTS);
      }
      previousId = number;
      Reversal reversal = reversal(query, claim, pair, maxPositions - positions);
      positions += reversal.positions();
      earliestSnapshotTick = Math.max(earliestSnapshotTick, reversal.finished().orElse(0));
      selected.add(reversal);
    }

    return new Evidence(selected, earliestSnapshotTick, (int) positions);
  }

  /// Binds the claim and target to the completed rollback, with both ownership changes recorded.
  private Reversal reversal(
      Query query, RestorationComparison.Receipt claim, ReversalPair pair, long remaining)
      throws EngineIoException {
    StoredReceipt receipt = pair.reversal();
    if (!(receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback)
        || !rollback.rollsBack().equals(claim.rollsBack())
        || !(receipt.status() instanceof StoredReceipt.Status.Done completion)
        || !receipt.planId().equals(query.planId())
        || !receipt.server().equals(query.server())
        || receipt.indexAfter().isEmpty()
        || !claim.request().equals(fingerprint(receipt))) {
      throw new Refused(Reason.RECEIPTS);
    }

    StoredReceipt applied = pair.original();
    if (!(applied.status() instanceof StoredReceipt.Status.RolledBack)
        || applied.indexAfter().isEmpty()) {
      throw new Refused(Reason.RECEIPTS);
    }
    OptionalLong finished = finishTick(receipt, completion);
    long positions = receipt.request().cellCount() + rollback.left().size();
    if (positions > remaining) {
      throw new Refused(Reason.LIMIT);
    }
    return new Reversal(receipt, rollback, finished, receipts.checkReversalPair(pair, positions));
  }

  private static Optional<String> fingerprint(StoredReceipt receipt) {
    return receipt.indexOnly() ? Optional.empty() : Optional.of(receipt.requestFingerprint());
  }

  /// A sent reversal needs a finish tick from the result that attests to its exact request bytes.
  private static OptionalLong finishTick(
      StoredReceipt receipt, StoredReceipt.Status.Done completion) {
    if (receipt.indexOnly()) {
      return OptionalLong.empty();
    }
    TransactionState state = completion.result().orElseThrow(() -> new Refused(Reason.RECEIPTS));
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
        var source = receipts.cells(receipt);
        ReversalHeader request = reversal.header().orElseThrow();
        if (request.purpose() != Purpose.PLAN) {
          throw new Refused(Reason.RECEIPTS);
        }
        comparison.dimension(request.dimension());
        var equality = new Equality(request.masks());
        WaterWrites writes = receipt.sentRequest().runningWater();
        int[] ordinal = {0};
        source.walk(cell ->
            comparison.write(
                cell, equality, writes.contains(ordinal[0]++) ? Air.RUNNING_WATER : Air.EXACT));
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
    private void write(Cell cell, Equality equality, Air air) {
      Position at = Coordinates.fromSync(cell.at());
      claim(at);
      Optional<Content> held = view.read(at);
      if (held.isEmpty()) {
        uncovered = true;
      } else if (!ContentEquality.holds(equality, state(held.get()), state(cell.write()), air)) {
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
