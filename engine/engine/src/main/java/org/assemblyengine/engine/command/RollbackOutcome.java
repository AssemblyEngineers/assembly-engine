package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;

/// How a rollback ended: the receipt rolled back, declined because the store says it cannot be, or
/// refused with the findings that say why. A refusal is a result, not an exception.
public sealed interface RollbackOutcome
    permits RollbackOutcome.RolledBack,
        RollbackOutcome.StagesRolledBack,
        RollbackOutcome.Stopped,
        RollbackOutcome.SharedBlocked {
  /// One checked obstacle in a shared world's recorded history.
  record SharedBlocker(
      String receiptId,
      String assembly,
      String dimension,
      long x,
      long y,
      long z,
      String cause,
      boolean retained) {}

  /// The shared history explains the refusal and identifies the next reversible change, if any.
  record SharedBlocked(String message, List<SharedBlocker> blockers, Optional<String> undoFirst)
      implements RollbackOutcome {
    /// Preserve the history order after the lock is released.
    public SharedBlocked {
      blockers = List.copyOf(blockers);
    }
  }

  /// A rollback that did not go on, whatever the reason, with the findings that say why.
  sealed interface Stopped extends RollbackOutcome permits Declined, Refused {
    /// What stopped the rollback.
    List<Finding> findings();
  }

  /// Why a live rollback did not write a cell back, as the rollback receipt's `left` says.
  enum LeftCause {
    /// The cell held other content than the apply wrote when the rollback read it.
    CHANGED,
    /// A block someone placed beside, above or below the cell would lose its support.
    SUPPORT,
    /// The cell is in a unit with a cell that stayed for one of the other causes.
    UNIT;

    /// The value of `cause` in `left`.
    public String text() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// A cell a live rollback did not write back.
  ///
  /// @param x the cell's x
  /// @param y the cell's y
  /// @param z the cell's z
  /// @param cause why it stayed
  record LeftCell(long x, long y, long z, LeftCause cause) {}

  /// Whether the applied receipt names turning soil on either side of any write.
  enum Soil {
    PRESENT,
    ABSENT
  }

  /// The rollback ended `done`, the rollback receipt is `done` and the apply receipt is
  /// `rolled_back`.
  ///
  /// @param receiptId the rollback receipt's id
  /// @param rolledBack the id of the apply receipt it undid
  /// @param path the rollback receipt's directory relative to the site, with `/` between names
  /// @param cells the count of cells in the rollback receipt's request
  /// @param left the cells a live rollback did not write back, in the order of the receipt's `left`
  /// @param soil whether the applied receipt includes turning soil
  record RolledBack(
      String receiptId, String rolledBack, String path, long cells, List<LeftCell> left, Soil soil)
      implements RollbackOutcome {
    /// Copies the cells left.
    public RolledBack {
      left = List.copyOf(left);
    }

    /// A rollback with no turning soil.
    public RolledBack(
        String receiptId, String rolledBack, String path, long cells, List<LeftCell> left) {
      this(receiptId, rolledBack, path, cells, left, Soil.ABSENT);
    }

    /// A rollback that wrote back every cell.
    public RolledBack(String receiptId, String rolledBack, String path, long cells) {
      this(receiptId, rolledBack, path, cells, List.of());
    }
  }

  /// A rollback with `--stage` that rolled back the `done` stages of a plan, last first, and why it
  /// did not go on to the next stage when it did not.
  ///
  /// @param rolledBack the stages this run rolled back, in the order it rolled them back; at least
  ///   one, since a run that rolls back none is [Declined] or [Refused]
  /// @param findings what stopped the run at the stage after them; empty when every `done` stage of
  ///   the plan is now rolled back
  /// @param declined the structured refusal of the first stage that could not be undone
  record StagesRolledBack(
      List<StageRolledBack> rolledBack, List<Finding> findings, Optional<Declined> declined)
      implements RollbackOutcome {
    /// A completed run or a stop with only findings.
    public StagesRolledBack(List<StageRolledBack> rolledBack, List<Finding> findings) {
      this(rolledBack, findings, Optional.empty());
    }

    /// Copies the stages and the findings.
    public StagesRolledBack {
      rolledBack = List.copyOf(rolledBack);
      findings = List.copyOf(findings);
    }
  }

  /// A stage whose rollback transaction ended `done`.
  ///
  /// @param stage the stage's index in `stages.json`
  /// @param receiptId the rollback receipt's id
  /// @param rolledBack the id of the stage receipt it undid
  /// @param path the rollback receipt's directory relative to the site, with `/` between names
  /// @param cells the count of cells in the rollback receipt's request
  /// @param left the cells a live rollback did not write back, in the order of the receipt's `left`
  /// @param soil whether the stage receipt includes turning soil
  record StageRolledBack(
      int stage,
      String receiptId,
      String rolledBack,
      String path,
      long cells,
      List<LeftCell> left,
      Soil soil) {
    /// Copies the cells left.
    public StageRolledBack {
      left = List.copyOf(left);
    }

    /// A stage with no turning soil.
    public StageRolledBack(
        int stage,
        String receiptId,
        String rolledBack,
        String path,
        long cells,
        List<LeftCell> left) {
      this(stage, receiptId, rolledBack, path, cells, left, Soil.ABSENT);
    }

    /// A stage whose rollback wrote back every cell.
    public StageRolledBack(
        int stage, String receiptId, String rolledBack, String path, long cells) {
      this(stage, receiptId, rolledBack, path, cells, List.of());
    }
  }

  /// Why the receipt cannot be rolled back, from the receipt store as reconciliation left it and
  /// the ownership index.
  enum Reason {
    /// The store holds no receipt with that id.
    UNKNOWN_RECEIPT,
    /// The receipt is a rollback receipt, which is never rolled back.
    NOT_AN_APPLY,
    /// The receipt is a live apply's, since it holds `review.json`, and the server is a sandbox.
    /// The rollback would leave the live world built and still mark the receipt rolled back.
    LIVE_APPLY,
    /// The server is live and the receipt was sent to another. The rollback would read and write a
    /// world the apply never wrote.
    OTHER_SERVER,
    /// The server is live and did not read a cell of the receipt's request as known, so nothing
    /// shows whether the cell still holds what the apply wrote.
    UNKNOWN_CONTENT,
    /// The apply did not end `done`, and only a `done` apply is rolled back.
    NOT_DONE,
    /// A later stage of the receipt's plan is still `done`, so the stages would not be undone last
    /// first.
    LATER_STAGE,
    /// `--stage` names an apply receipt of a plan made without `--stage`.
    NOT_STAGED,
    /// A rollback of it is done, so it is rolled back.
    ALREADY_ROLLED_BACK,
    /// A later apply's scoped claim is active at a cell of its request: the index holds a live
    /// record of a scoped role that a later receipt merged there. It outranks `TOUCHED`, which
    /// holds for the same cell.
    CLAIMED,
    /// A later apply wrote a cell of its request again, by the store or by the index, so the
    /// rollback would overwrite it, or the index shows a later apply wrote or adopted a cell its
    /// plan adopted, so an unmerge would revive what the apply retired there.
    TOUCHED,
    /// An acceptance of drift retired a record the apply merged, so the world lost content the
    /// apply wrote and an unmerge could not tell which cells it still owns.
    ACCEPTED,
    /// A later apply that is done keeps a position of the request in its `supports`, so a block it
    /// placed stands on, hangs from or is attached to a cell the rollback would write back, and the
    /// game would remove that block and drop it as an item.
    DEPENDENT
  }

  /// One surviving later apply's evidence at a position the rollback would change. A retained
  /// dependency survives a partial reversal and cannot be undone a second time.
  record Blocker(
      String receiptId,
      String assembly,
      String dimension,
      long x,
      long y,
      long z,
      Reason reason,
      List<String> owners,
      boolean retained) {
    /// The primary owner comes first, followed by the co-owners in index order.
    public Blocker {
      owners = List.copyOf(owners);
    }

    /// Evidence without a named owner, such as a direct write outside the index.
    public Blocker(
        String receiptId,
        String assembly,
        String dimension,
        long x,
        long y,
        long z,
        Reason reason) {
      this(receiptId, assembly, dimension, x, y, z, reason, List.of(), false);
    }
  }

  /// The receipt cannot be rolled back. The rollback sent no request of its own, wrote no receipt
  /// and did not change the index; only reconciliation, which comes first, may have.
  ///
  /// @param receiptId the id that was asked for
  /// @param reason why the store does not allow the rollback
  /// @param placedAt the id of the receipt whose directory the finding is placed at: the one asked
  ///   for, except for `DEPENDENT`, where it is the later receipt with the lowest id that holds the
  ///   rollback back by that reason
  /// @param notPutBack the `AE6019` finding of the asked receipt, when it is a failed apply or
  ///   rollback that left cells, since the reason for declining it does not say that blocks may
  ///   still stand
  /// @param directory the receipt sequence relative to the root
  /// @param blockers the later applies in receipt order, with each distinct position and reason
  record Declined(
      String receiptId,
      Reason reason,
      String placedAt,
      Optional<Finding> notPutBack,
      String directory,
      List<Blocker> blockers)
      implements Stopped {
    /// Keep the reported evidence independent of later changes to the caller's collection.
    public Declined {
      blockers = List.copyOf(blockers);
    }

    /// A refusal using the site's receipt sequence.
    public Declined(
        String receiptId, Reason reason, String placedAt, Optional<Finding> notPutBack) {
      this(receiptId, reason, placedAt, notPutBack, "receipts", List.of());
    }

    /// The latest blocker can be undone first unless its reversal already left cells behind.
    public Optional<String> undoFirst() {
      return blockers.isEmpty() || blockers.getLast().retained()
          ? Optional.empty()
          : Optional.of(blockers.getLast().receiptId());
    }

    /// A refusal placed at the directory of the receipt that was asked for.
    public Declined(String receiptId, Reason reason) {
      this(receiptId, reason, receiptId);
    }

    /// A refusal of a receipt that left no cell behind.
    public Declined(String receiptId, Reason reason, String placedAt) {
      this(receiptId, reason, placedAt, Optional.empty());
    }

    @Override
    public List<Finding> findings() {
      return Stream.concat(Stream.of(finding()), notPutBack.stream()).toList();
    }

    /// The finding that gives the reason: `AE6009`, named by the receipt id and placed at the
    /// directory the receipt has or would have.
    public Finding finding() {
      Cause cause =
          switch (reason) {
            case UNKNOWN_RECEIPT -> Cause.UNKNOWN;
            case NOT_AN_APPLY -> Cause.NOT_APPLY;
            case LIVE_APPLY -> Cause.LIVE_APPLY;
            case OTHER_SERVER -> Cause.OTHER_SERVER;
            case UNKNOWN_CONTENT -> Cause.UNKNOWN_CONTENT;
            case NOT_DONE -> Cause.NOT_DONE;
            case LATER_STAGE -> Cause.LATER_STAGE;
            case NOT_STAGED -> Cause.NOT_STAGED;
            case ALREADY_ROLLED_BACK -> Cause.ROLLED_BACK;
            case CLAIMED -> Cause.CLAIMED;
            case TOUCHED -> Cause.TOUCHED;
            case ACCEPTED -> Cause.ACCEPTED;
            case DEPENDENT -> Cause.DEPENDENT;
          };

      var place = new Place.WholeFile(directory + "/" + placedAt);
      return new Finding.Named(Code.ROLLBACK_RECEIPT, cause, place, receiptId);
    }
  }

  /// The rollback did not succeed. A refusal before the rollback receipt is prepared leaves no
  /// trace in any site beyond what reconciliation, which comes first, wrote. A refusal after that
  /// has a receipt, which a finding names by its place: `failed` when the transaction's end, a
  /// refusal that reserves no key or `key_used` is known, and `prepared` when the key's fate is
  /// unknown. The apply receipt stays `done` in every case.
  ///
  /// @param findings what refused the rollback, at least one
  record Refused(List<Finding> findings) implements Stopped {
    /// Copies the findings and requires a reason for the refusal.
    public Refused {
      findings = List.copyOf(findings);
      if (findings.isEmpty()) {
        throw new IllegalArgumentException("a refusal has no findings");
      }
    }
  }
}
