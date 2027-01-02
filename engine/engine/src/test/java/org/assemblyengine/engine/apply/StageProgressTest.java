package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins where the stages of a plan stand in a receipt store: a stage is applied exactly when its
/// latest receipt is done, and a stage applied after one that is not is found.
class StageProgressTest {
  private static final String PLAN = "p-7ec90a3f5aa5d8b2";
  private static final String SERVER = "sandbox";

  private static TransactionState state(String key, Progress progress) {
    var recorded = new TransactionState.Request.Recorded("sha256:" + "0".repeat(64));

    return new TransactionState(key, recorded, 1, 1, progress);
  }

  private static StoredReceipt receipt(int number, String plan, OptionalInt stage, Progress end) {
    String id = String.format("r-%012d", number);
    String key = plan + ":" + id;

    StoredReceipt.Status status;
    if (end instanceof Progress.Done) {
      status = new StoredReceipt.Status.Done(state(key, end));
    } else if (end instanceof Progress.Failed) {
      status = new StoredReceipt.Status.Failed(state(key, end));
    } else {
      status = new StoredReceipt.Status.Prepared();
    }

    return withStatus(number, plan, stage, status);
  }

  private static StoredReceipt withStatus(
      int number, String plan, OptionalInt stage, StoredReceipt.Status status) {
    String id = String.format("r-%012d", number);

    return new StoredReceipt(
        id,
        new StoredReceipt.Kind.Apply(List.of(), stage),
        plan,
        SERVER,
        new StoredReceipt.Request.Sent(plan + ":" + id, 1, 1000, "sha256:" + "0".repeat(64)),
        status,
        Optional.empty());
  }

  // The receipt as if its request had been sent to another server.
  private static StoredReceipt sentTo(String server, StoredReceipt receipt) {
    return new StoredReceipt(
        receipt.id(),
        receipt.kind(),
        receipt.planId(),
        server,
        receipt.request(),
        receipt.status(),
        receipt.indexAfter());
  }

  private static final Progress DONE = new Progress.Done(2);
  private static final Progress FAILED =
      new Progress.Failed(
          new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0),
          2,
          List.of());

  private static StoredReceipt done(int number, int stage) {
    return receipt(number, PLAN, OptionalInt.of(stage), DONE);
  }

  private static StoredReceipt failed(int number, int stage) {
    return receipt(number, PLAN, OptionalInt.of(stage), FAILED);
  }

  @Test
  void sharedRollbackSkipsAnIndexedInverseWhileItsApplyStillSaysDone() {
    var first = done(1, 0).withIndexAfter("sha256:" + "1".repeat(64));
    var second = done(2, 1).withIndexAfter("sha256:" + "2".repeat(64));
    var third = done(3, 1);
    var inverse =
        new StoredReceipt(
            third.id(),
            new StoredReceipt.Kind.Rollback(second.id(), List.of()),
            PLAN,
            SERVER,
            third.request(),
            third.status(),
            Optional.of("sha256:" + "3".repeat(64)));
    var receipts = List.of(first, second, inverse);
    assertEquals(List.of(first), Rollbacker.sharedDoneStages(receipts, second));
  }

  @Test
  void aStoreWithNoReceiptHasNoStageApplied() {
    var progress = StageProgress.of(PLAN, SERVER, 3, List.of());

    assertEquals(List.of(false, false, false), progress.applied());
    assertEquals(0, progress.firstUnapplied());
    assertFalse(progress.appliedPastUnapplied());
  }

  @Test
  void aStageIsAppliedExactlyWhenItsLatestReceiptIsDone() {
    // Stage 1 failed and was sent again, so its latest receipt is the third.
    var progress =
        StageProgress.of(
            PLAN, SERVER, 3, List.of(done(1, 0), failed(2, 1), done(3, 1), failed(4, 2)));

    assertEquals(List.of(true, true, false), progress.applied());
    assertEquals(2, progress.firstUnapplied());
    assertFalse(progress.appliedPastUnapplied());
  }

  @Test
  void aLaterFailedReceiptUnappliesAStage() {
    var progress = StageProgress.of(PLAN, SERVER, 2, List.of(done(1, 0), done(2, 1), failed(3, 1)));

    assertEquals(List.of(true, false), progress.applied());
  }

  @Test
  void aPreparedOrRolledBackReceiptIsNotApplied() {
    var prepared = receipt(1, PLAN, OptionalInt.of(0), new Progress.Queued());
    var rolledBack =
        withStatus(
            2,
            PLAN,
            OptionalInt.of(1),
            new StoredReceipt.Status.RolledBack(state(PLAN + ":r-000000000002", DONE)));

    assertEquals(
        List.of(false, false),
        StageProgress.of(PLAN, SERVER, 2, List.of(prepared, rolledBack)).applied());
  }

  @Test
  void everyStageAppliedLeavesNoFirstUnapplied() {
    var progress = StageProgress.of(PLAN, SERVER, 2, List.of(done(1, 0), done(2, 1)));

    assertEquals(2, progress.firstUnapplied());
    assertFalse(progress.appliedPastUnapplied());
  }

  @Test
  void aStageAppliedAfterAnUnappliedOneIsFound() {
    // Stage 1 is applied while stage 0 failed.
    var progress = StageProgress.of(PLAN, SERVER, 3, List.of(failed(1, 0), done(2, 1)));

    assertEquals(0, progress.firstUnapplied());
    assertTrue(progress.appliedPastUnapplied());
  }

  @Test
  void aStageAppliedBeforeTheFirstUnappliedOneIsNotPastIt() {
    var progress = StageProgress.of(PLAN, SERVER, 3, List.of(done(1, 0), failed(2, 1)));

    assertFalse(progress.appliedPastUnapplied());
  }

  @Test
  void receiptsOfAnotherPlanAndOfNoStageAreLeftOut() {
    var other = receipt(1, "p-0000000000000000", OptionalInt.of(0), DONE);
    var unstaged = receipt(2, PLAN, OptionalInt.empty(), DONE);
    var beyond = done(3, 5);

    assertEquals(
        List.of(false, false),
        StageProgress.of(PLAN, SERVER, 2, List.of(other, unstaged, beyond)).applied());
  }

  @Test
  void receiptsToAnotherServerSayNothingOfThisOne() {
    // The live server has the first stage done and the second failed, and the sandbox has the
    // later receipts of both stages: its second stage is done past its failed first.
    var liveFirst = sentTo("live", done(1, 0));
    var liveSecond = sentTo("live", failed(2, 1));
    var sandboxFirst = failed(3, 0);
    var sandboxSecond = done(4, 1);
    var receipts = List.of(liveFirst, liveSecond, sandboxFirst, sandboxSecond);

    var live = StageProgress.of(PLAN, "live", 2, receipts);
    var sandbox = StageProgress.of(PLAN, SERVER, 2, receipts);
    var neither = StageProgress.of(PLAN, "elsewhere", 2, receipts);

    assertEquals(List.of(true, false), live.applied());
    assertFalse(live.appliedPastUnapplied());
    assertEquals(List.of(false, true), sandbox.applied());
    assertTrue(sandbox.appliedPastUnapplied());
    assertEquals(List.of(false, false), neither.applied());
  }

  @Test
  void theSandboxIsJudgedByItsOwnReceiptsWhenAnotherServersComeAfterThem() {
    // The sandbox finished both stages, and the live server then failed both, so the later
    // receipts of each stage are the live server's.
    var receipts =
        List.of(done(1, 0), done(2, 1), sentTo("live", failed(3, 0)), sentTo("live", failed(4, 1)));

    var sandbox = StageProgress.of(PLAN, SERVER, 2, receipts);
    var live = StageProgress.of(PLAN, "live", 2, receipts);

    assertEquals(List.of(true, true), sandbox.applied());
    assertEquals(2, sandbox.firstUnapplied());
    assertEquals(List.of(false, false), live.applied());
  }
}
