package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReceipts.SERVER;
import static org.assemblyengine.engine.apply.RollbackReceipts.done;
import static org.assemblyengine.engine.apply.RollbackReplies.described;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins rollback stage ordering and batch rollback against a scripted sync mod.
class RollbackStageTest {
  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  // Writes the receipt of a stage of a plan sent to the sandbox, done and merged, whose request is
  // one cell at the position.
  private StoredReceipt stage(String plan, int stage, Position at) throws IOException {
    return stage(plan, SERVER, stage, at);
  }

  // The same for a stage sent to the server given.
  private StoredReceipt stage(String plan, String server, int stage, Position at)
      throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var store = new ReceiptStore(site);

    StoredReceipt prepared =
        store.prepareStage(
            new ReceiptStore.ApplyInputs(
                plan, server, List.of(), List.of(), List.of(), Optional.empty()),
            stage,
            new ReceiptStore.Review(Optional.empty()),
            id ->
                new TransactionRequest(
                    plan + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(at, air, stone)))));
    StoredReceipt done = store.complete(prepared, done(prepared, 1728003));

    return IndexSites.merge(site, done, IndexSites.plan(plan, store.request(done), "stairs"));
  }

  // A plan of three stages, one cell each, applied in order: the receipts r-1, r-2 and r-3.
  private void threeStages() throws IOException {
    stage(PLAN, 0, new Position(0, 0, 0));
    stage(PLAN, 1, new Position(1, 0, 0));
    stage(PLAN, 2, new Position(2, 0, 0));
  }

  // A sandbox that answers the submission of each rollback receipt in turn with the state given.
  private ScriptedMod stagesSandbox(TransactionState... ends) throws IOException {
    var sandbox = new ScriptedMod();
    siteFiles.servers(sandbox, Sandbox.YES);

    var replies = new Reply[ends.length];
    for (int i = 0; i < ends.length; i++) {
      replies[i] = reply(202, ends[i]);
    }
    sandbox.on("GET /v1/info", info(1)).on("POST /v1/transactions", replies);

    return sandbox;
  }

  private static TransactionState ended(String rollbackId, Progress progress, long written) {
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);

    return new TransactionState(keyOf(rollbackId), request, 1, written, progress);
  }

  private RollbackOutcome rollBackStages(String id) throws IOException {
    return new Rollbacker(site).rollBackStages(id, "servers.json", "sandbox", _ -> {});
  }

  @Test
  void declinesAStageWhileALaterStageOfItsPlanIsDone() throws IOException {
    threeStages();

    try (var sandbox = stagesSandbox()) {
      // Neither the first nor the middle stage goes while the last is done.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.LATER_STAGE),
          siteFiles.rollBack("r-000000000001"));
      assertEquals(
          new RollbackOutcome.Declined("r-000000000002", Reason.LATER_STAGE),
          siteFiles.rollBack("r-000000000002"));

      assertEquals(List.of(), sandbox.requests());
    }

    assertEquals(
        List.of("r-000000000001", "r-000000000002", "r-000000000003"), receiptFiles.receipts());
  }

  @Test
  void rollsBackAStageOnceTheStagesAfterItAreRolledBack() throws IOException {
    threeStages();

    try (var sandbox = stagesSandbox(ended("r-000000000004", new Progress.Done(2), 1))) {
      // The last stage has no stage after it.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000003"));
      assertEquals(1, posts(sandbox));
    }

    try (var sandbox = stagesSandbox(ended("r-000000000005", new Progress.Done(2), 1))) {
      // The stage after the middle one is no longer done.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000002"));
      assertEquals(1, posts(sandbox));
    }

    assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"rolled_back\"}"));
  }

  @Test
  void aStageOfAnotherPlanHoldsNoStageBack() throws IOException {
    stage(PLAN, 0, new Position(0, 0, 0));
    stage("p-0000000000000002", 1, new Position(1, 0, 0));

    try (var sandbox = stagesSandbox(ended("r-000000000003", new Progress.Done(2), 1))) {
      // Only the stages of the receipt's own plan count.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, posts(sandbox));
    }
  }

  @Test
  void aStageDoneOnAnotherServerHoldsNoStageBack() throws IOException {
    stage(PLAN, "elsewhere", 0, new Position(0, 0, 0));
    stage(PLAN, "elsewhere", 1, new Position(1, 0, 0));
    stage(PLAN, SERVER, 0, new Position(0, 0, 0));

    try (var sandbox = stagesSandbox(ended("r-000000000004", new Progress.Done(2), 1))) {
      // The other server's second stage is done, and says nothing of the sandbox's first.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000003"));
      assertEquals(1, posts(sandbox));
    }

    // The other server's own first stage is held back by its second.
    assertEquals(
        new RollbackOutcome.Declined("r-000000000001", Reason.LATER_STAGE),
        siteFiles.rollBack("r-000000000001"));
  }

  @Test
  void aLaterStageOfTheSameServerHoldsAStageBackWhateverAnotherServerHolds() throws IOException {
    stage(PLAN, "elsewhere", 0, new Position(0, 0, 0));
    stage(PLAN, SERVER, 0, new Position(0, 0, 0));
    stage(PLAN, SERVER, 1, new Position(1, 0, 0));

    assertEquals(
        new RollbackOutcome.Declined("r-000000000002", Reason.LATER_STAGE),
        siteFiles.rollBack("r-000000000002"));
  }

  @Test
  void rollsBackTheStagesOfOneServerAndNoStageAnotherServerHolds() throws IOException {
    stage(PLAN, "elsewhere", 0, new Position(0, 0, 0));
    stage(PLAN, "elsewhere", 1, new Position(1, 0, 0));
    stage(PLAN, SERVER, 0, new Position(0, 0, 0));
    stage(PLAN, SERVER, 1, new Position(1, 0, 0));

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000005", new Progress.Done(2), 1),
            ended("r-000000000006", new Progress.Done(2), 1))) {
      RollbackOutcome outcome = rollBackStages("r-000000000003");

      // The sandbox's two stages go, last first, and the other server's stay done.
      assertEquals(
          List.of(1, 0),
          assertInstanceOf(RollbackOutcome.StagesRolledBack.class, outcome).rolledBack().stream()
              .map(RollbackOutcome.StageRolledBack::stage)
              .toList());
      assertEquals(2, posts(sandbox));
    }

    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
    assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"done\"}"));
  }

  @Test
  void aReceiptOfAPlanWithNoStagesHasNoLaterStage() throws IOException {
    receiptFiles.appliedReceipt();
    stage(PLAN, 1, new Position(5, 0, 0));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, posts(sandbox));
    }
  }

  private static long posts(ScriptedMod sandbox) {
    return sandbox.requests().stream().filter(request -> request.startsWith("POST ")).count();
  }

  @Test
  void rollsBackEveryDoneStageLastFirstOnReceiptEach() throws IOException {
    threeStages();

    assertEquals(3, IndexSites.view(site).recordCount());

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000004", new Progress.Done(2), 1),
            ended("r-000000000005", new Progress.Done(2), 1),
            ended("r-000000000006", new Progress.Done(2), 1))) {
      // Any stage receipt names the plan, and the stages go last first.
      RollbackOutcome outcome = rollBackStages("r-000000000002");

      assertEquals(
          new RollbackOutcome.StagesRolledBack(
              List.of(
                  new RollbackOutcome.StageRolledBack(
                      2, "r-000000000004", "r-000000000003", "receipts/r-000000000004", 1),
                  new RollbackOutcome.StageRolledBack(
                      1, "r-000000000005", "r-000000000002", "receipts/r-000000000005", 1),
                  new RollbackOutcome.StageRolledBack(
                      0, "r-000000000006", "r-000000000001", "receipts/r-000000000006", 1)),
              List.of()),
          outcome);

      // The info is read again before each rollback receipt is prepared.
      String info = "GET /v1/info Bearer sandbox-key";
      String post = "POST /v1/transactions Bearer sandbox-key";

      assertEquals(List.of(info, post, info, post, info, post), sandbox.requests());
    }

    for (String id : List.of("r-000000000001", "r-000000000002", "r-000000000003")) {
      assertTrue(receiptFiles.receipt(id).endsWith("\"state\":\"rolled_back\"}"), id);
    }

    assertTrue(
        receiptFiles.receipt("r-000000000004").contains("\"rolls_back\":\"r-000000000003\""));
    assertTrue(
        receiptFiles.receipt("r-000000000005").contains("\"rolls_back\":\"r-000000000002\""));
    assertTrue(
        receiptFiles.receipt("r-000000000006").contains("\"rolls_back\":\"r-000000000001\""));

    // Each unmerge came before the next stage was decided, and the last leaves no live record.
    assertEquals("r-000000000006", IndexSites.view(site).manifest().receipt());
    assertEquals(0, IndexSites.view(site).recordCount());

    receiptFiles.assertStoreReads();
  }

  @Test
  void rollsBackTheStagesThatAreStillDoneWhenOneIsRolledBackAlready() throws IOException {
    threeStages();

    try (var sandbox = stagesSandbox(ended("r-000000000004", new Progress.Done(2), 1))) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000003"));
      assertEquals(1, posts(sandbox));
    }

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000005", new Progress.Done(2), 1),
            ended("r-000000000006", new Progress.Done(2), 1))) {
      // The receipt named is the rolled back stage; it names the plan.
      RollbackOutcome outcome = rollBackStages("r-000000000003");

      assertEquals(2, posts(sandbox));
      assertEquals(
          List.of(1, 0),
          assertInstanceOf(RollbackOutcome.StagesRolledBack.class, outcome).rolledBack().stream()
              .map(RollbackOutcome.StageRolledBack::stage)
              .toList());
    }
  }

  @Test
  void stopsAtTheFirstStageWhoseRollbackFailsAndLeavesTheStagesBeforeItDone() throws IOException {
    threeStages();
    var failure =
        new Failure(
            FailureCode.EXPECTATION_FAILED,
            "A cell does not hold the content the transaction expects.",
            List.of(new Place.AtCell(new Position(1, 0, 0))),
            0);

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000004", new Progress.Done(2), 1),
            ended("r-000000000005", new Progress.Failed(failure, 2, List.of()), 0),
            ended("r-000000000006", new Progress.Done(2), 1))) {
      RollbackOutcome outcome = rollBackStages("r-000000000001");

      // The third request is never sent.
      StagesRolledBackAssert.of(outcome)
          .rolledBack(1)
          .stopsWith(List.of("AE6007 expectation_failed"));
      assertEquals(4, sandbox.requests().size());
    }

    assertTrue(receiptFiles.receipt("r-000000000003").endsWith("\"state\":\"rolled_back\"}"));
    assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"done\"}"));
    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
    assertEquals(
        List.of(
            "r-000000000001",
            "r-000000000002",
            "r-000000000003",
            "r-000000000004",
            "r-000000000005"),
        receiptFiles.receipts());
  }

  @Test
  void declinesTheStageAfterTheFirstWhenALaterReceiptTouchedItsCell() throws IOException {
    threeStages();
    // Another plan applied over the middle stage's cell, merged after it.
    stage("p-0000000000000002", 0, new Position(1, 0, 0));

    try (var sandbox = stagesSandbox(ended("r-000000000005", new Progress.Done(2), 1))) {
      RollbackOutcome outcome = rollBackStages("r-000000000001");

      // The last stage goes, and the middle one is held back by `touched`.
      StagesRolledBackAssert.of(outcome).rolledBack(1).stopsWith(List.of("AE6009 touched"));
      assertEquals(1, posts(sandbox));
    }
  }

  @Test
  void rollsBackTheStagesOfTheNamedPlanAndNoStageOfAnotherPlan() throws IOException {
    stage(PLAN, 0, new Position(0, 0, 0));
    stage(PLAN, 1, new Position(1, 0, 0));
    stage("p-0000000000000002", 0, new Position(5, 0, 0));

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000004", new Progress.Done(2), 1),
            ended("r-000000000005", new Progress.Done(2), 1),
            ended("r-000000000006", new Progress.Done(2), 1))) {
      RollbackOutcome outcome = rollBackStages("r-000000000001");

      // The stage of the other plan is no stage of this plan.
      StagesRolledBackAssert.of(outcome).rolledBack(2).stopsWith(List.of());
      assertEquals(2, posts(sandbox));
    }

    assertTrue(receiptFiles.receipt("r-000000000003").endsWith("\"state\":\"done\"}"));
    assertEquals(
        List.of(
            "r-000000000001",
            "r-000000000002",
            "r-000000000003",
            "r-000000000004",
            "r-000000000005"),
        receiptFiles.receipts());
  }

  @Test
  void handsOverEachStageAsItEndsSoAFaultAtALaterStageLosesNone() throws IOException {
    threeStages();
    var seen = new ArrayList<RollbackOutcome.StageRolledBack>();

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000004", new Progress.Done(2), 1),
            ended("r-000000000005", new Progress.Done(2), 1))) {
      // The request of the middle stage is gone by the time that stage is
      // decided, which is an I/O failure after the last stage was rolled back.
      assertThrows(
          EngineIoException.class,
          () ->
              new Rollbacker(site)
                  .rollBackStages(
                      "r-000000000001",
                      "servers.json",
                      "sandbox",
                      stage -> {
                        seen.add(stage);
                        try {
                          Files.delete(site.resolve("receipts/r-000000000002/request.json"));
                        } catch (IOException e) {
                          throw new UncheckedIOException(e);
                        }
                      }));

      assertEquals(1, posts(sandbox));
    }

    assertEquals(
        List.of(
            new RollbackOutcome.StageRolledBack(
                2, "r-000000000004", "r-000000000003", "receipts/r-000000000004", 1)),
        seen);
  }

  @Test
  void declinesAnUnstagedReceiptAndARollbackReceiptWithStage() throws IOException {
    receiptFiles.appliedReceipt();

    try (var sandbox = stagesSandbox()) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.NOT_STAGED),
          rollBackStages("r-000000000001"));
      assertEquals(List.of(), sandbox.requests());
    }

    try (var sandbox = siteFiles.doneSandbox("r-000000000002")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, posts(sandbox));
    }

    try (var sandbox = stagesSandbox()) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000002", Reason.NOT_AN_APPLY),
          rollBackStages("r-000000000002"));
      assertEquals(
          new RollbackOutcome.Declined("r-000000000009", Reason.UNKNOWN_RECEIPT),
          rollBackStages("r-000000000009"));
      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void declinesWithTheCauseOfTheNamedReceiptWhenNoStageIsDone() throws IOException {
    threeStages();

    try (var sandbox =
        stagesSandbox(
            ended("r-000000000004", new Progress.Done(2), 1),
            ended("r-000000000005", new Progress.Done(2), 1),
            ended("r-000000000006", new Progress.Done(2), 1))) {
      assertInstanceOf(RollbackOutcome.StagesRolledBack.class, rollBackStages("r-000000000001"));
      assertEquals(3, posts(sandbox));
    }

    try (var sandbox = stagesSandbox()) {
      // Every stage is rolled back, so the named one is refused as it is without
      // `--stage`.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.ALREADY_ROLLED_BACK),
          rollBackStages("r-000000000001"));
      assertEquals(List.of(), sandbox.requests());
    }
  }

  /// Reads a staged outcome's stages and what stopped it.
  private record StagesRolledBackAssert(RollbackOutcome.StagesRolledBack outcome) {
    static StagesRolledBackAssert of(RollbackOutcome outcome) {
      return new StagesRolledBackAssert(
          assertInstanceOf(RollbackOutcome.StagesRolledBack.class, outcome));
    }

    StagesRolledBackAssert rolledBack(int count) {
      assertEquals(count, outcome.rolledBack().size());

      return this;
    }

    void stopsWith(List<String> findings) {
      assertEquals(findings, described(outcome.findings()));
    }
  }
}
