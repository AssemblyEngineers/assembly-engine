package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.sync.protocol.Progress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the rollback of a staged plan that two servers each applied in full, from real applies:
/// every stage has a done receipt on each server, and each server's stages are judged alone.
class RehearsedPlanRollbackTest {
  @TempDir Path site;

  private String planId;
  private ApplyPlans plans;
  private ApplyServers servers;

  @BeforeEach
  void planTheFloorInTwoStages() throws IOException {
    var files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);

    plans.plan("minecraft:stone");
    planId = plans.planInTwoStages();
    new ApplyReview(files).noted(planId, "an image");
  }

  // The answer to the transaction of a receipt, done at the tick.
  private ScriptedMod.Reply ended(int receipt, long tick) {
    return ApplyReplies.state(planId + ":" + id(receipt), 1, 202, 1, new Progress.Done(tick));
  }

  // Applies the plan's two stages to the `first` server and then to the other, so the receipts r-1
  // and r-2 are the first server's and r-3 and r-4 the other's, and leaves both servers answering
  // the transactions that follow: the sandbox's `rollbacks` are the rollback receipts from r-5 on.
  private void appliedTo(String first, ScriptedMod sandbox, ScriptedMod live, int sandboxRollbacks)
      throws IOException {
    servers.liveServers(sandbox, live);
    for (ScriptedMod mod : List.of(sandbox, live)) {
      mod.on("GET /v1/info", ApplyReplies.info(1728000, ApplyReplies.SETTINGS))
          .on("GET /v1/registry", answer(plans.registry));
    }

    boolean sandboxFirst = first.equals("sandbox");
    var sandboxReplies = new ArrayList<ScriptedMod.Reply>();
    int next = sandboxFirst ? 1 : 3;
    sandboxReplies.add(ended(next, 1728003));
    sandboxReplies.add(ended(next + 1, 1728004));
    for (int rollback = 0; rollback < sandboxRollbacks; rollback++) {
      sandboxReplies.add(ended(5 + rollback, 1728100L + rollback));
    }
    sandbox.on("POST /v1/transactions", sandboxReplies.toArray(ScriptedMod.Reply[]::new));
    live.on(
        "POST /v1/transactions",
        ended(sandboxFirst ? 3 : 1, 1728005),
        ended(sandboxFirst ? 4 : 2, 1728006));

    String second = sandboxFirst ? "live" : "sandbox";
    assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, first, ApplyMode.APPLY));
    assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, second, ApplyMode.APPLY));
  }

  private String receipt(int number) throws IOException {
    return Files.readString(site.resolve("receipts").resolve(id(number)).resolve("receipt.json"));
  }

  @Test
  void aSandboxRollsBackItsStagesWhileTheLiveServersAreDone() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      appliedTo("live", sandbox, live, 2);

      RollbackOutcome outcome =
          new Rollbacker(site).rollBackStages(id(3), "servers.json", "sandbox", _ -> {});

      var rolledBack = assertInstanceOf(RollbackOutcome.StagesRolledBack.class, outcome);
      assertEquals(List.of(), rolledBack.findings());
      assertEquals(
          List.of(id(4), id(3)),
          rolledBack.rolledBack().stream()
              .map(RollbackOutcome.StageRolledBack::rolledBack)
              .toList());
    }

    // The live server's receipts are no part of the sandbox's rollback.
    assertTrue(receipt(1).contains("\"state\":\"done\""));
    assertTrue(receipt(2).contains("\"state\":\"done\""));
    assertTrue(receipt(3).contains("\"state\":\"rolled_back\""));
    assertTrue(receipt(4).contains("\"state\":\"rolled_back\""));
  }

  @Test
  void aSandboxRollsBackOneStageAtATimeWhileTheLiveServersAreDone() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      appliedTo("live", sandbox, live, 2);
      var rollbacker = new Rollbacker(site);

      // The sandbox's last stage is rolled back first, as its own stages require, and then its
      // first, though the live server's second stage is done after both.
      assertEquals(
          new RollbackOutcome.Declined(id(3), Reason.LATER_STAGE),
          rollbacker.rollBack(id(3), "servers.json", "sandbox"));
      assertInstanceOf(
          RollbackOutcome.RolledBack.class, rollbacker.rollBack(id(4), "servers.json", "sandbox"));
      assertInstanceOf(
          RollbackOutcome.RolledBack.class, rollbacker.rollBack(id(3), "servers.json", "sandbox"));
    }
  }

  @Test
  void aLiveApplyIsRefusedOnASandboxForWhatItIsNotForAStageOfTheSandboxes() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      appliedTo("sandbox", sandbox, live, 0);
      var rollbacker = new Rollbacker(site);

      // The live receipt named is refused where it is named, as the live apply it is.
      assertEquals(
          new RollbackOutcome.Declined(id(4), Reason.LIVE_APPLY),
          rollbacker.rollBackStages(id(4), "servers.json", "sandbox", _ -> {}));
      assertEquals(
          new RollbackOutcome.Declined(id(1), Reason.LATER_STAGE),
          rollbacker.rollBack(id(1), "servers.json", "sandbox"));
    }
  }
}
