package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyPlans.FLOOR;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.described;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.layered;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.core.ApplyMode;
import org.assemblyengine.engine.core.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins stage eligibility, execution order, resumption, and the cells each stage records.
class ApplyStagingTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;
  private ApplyReceipts receipts;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);
    receipts = new ApplyReceipts(files);

    planId = plans.plan("minecraft:stone");
  }

  // The requests a sandbox received, for the route.
  private static long count(ScriptedMod mod, String route) {
    return mod.requests().stream().filter(request -> request.startsWith(route)).count();
  }

  @Test
  void sendsEachStageInOrderUnderOneHoldOfTheLockAndMergesOnlyItsCells() throws IOException {
    planId = plans.planInTwoStages();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728004)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // A transaction and a receipt for each stage, in order.
      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(
          List.of(
              new ApplyOutcome.Sent(0, id(1), "receipts/" + id(1), 1),
              new ApplyOutcome.Sent(1, id(2), "receipts/" + id(2), 1)),
          staged.sent());
      assertEquals(List.of(), staged.findings());
      assertEquals(2, sandbox.posted().size());
      // The checks of the whole plan ran once, before the first request, and the
      // second stage's request expires from an info read after the first stage ended.
      assertEquals(1, count(sandbox, "GET /v1/registry"));
      assertEquals(1, sandbox.puts().size());
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests().stream().filter(request -> !request.startsWith("PUT")).toList());

      // Each request holds the units of its stage and no other.
      assertEquals(List.of(new Position(0, 0, 0)), positionsOf(sandbox.posted().get(0)));
      assertEquals(List.of(new Position(1, 0, 0)), positionsOf(sandbox.posted().get(1)));
      // The receipt names its stage.
      assertTrue(files.receipt(id(1)).contains("\"stage\":0"));
      assertTrue(files.receipt(id(2)).contains("\"stage\":1"));
      // Each stage's merge records its own cells under its own receipt, and the
      // second change starts from the manifest the first wrote.
      IndexView view = IndexSites.view(site);

      assertEquals(
          List.of(
              IndexRecord.live(new Position(0, 0, 0), 1, 1, 1),
              IndexRecord.live(new Position(1, 0, 0), 1, 1, 2)),
          view.records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
      assertEquals("r-000000000002", view.manifest().receipt());
      assertTrue(files.receipt(id(1)).contains("\"index\""));
      assertTrue(files.receipt(id(2)).contains("\"index\""));
    }
  }

  @Test
  void expiresEachStagesRequestFromTheInfoReadJustBeforeIt() throws IOException {
    planId = plans.planInTwoStages();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728004)));
      // The first info read serves the first stage, and the read after it serves the second.
      sandbox.on(
          "GET /v1/info",
          ApplyReplies.info(1000, ApplyReplies.SETTINGS),
          ApplyReplies.info(5000, ApplyReplies.SETTINGS));

      assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      List<Long> expiries = sandbox.posted().stream().map(body -> notAfterTickOf(body)).toList();
      assertEquals(
          List.of(1000 + ServerRules.EXPIRY_TICKS, 5000 + ServerRules.EXPIRY_TICKS), expiries);
    }
  }

  // The plan directory fixture whose site locks the block pack that gives the chest a payload.
  private static final Path CHESTS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "chest-payload");
  private static final Path CHEST_COMPONENTS = Path.of(".ae", "components");

  // The fixture holds one component jar, named by its digest, which the fixture lock pins.
  private static String chestJarName() throws IOException {
    try (var jars = Files.list(CHESTS.resolve(CHEST_COMPONENTS))) {
      return jars.map(jar -> jar.getFileName().toString()).sorted().toList().getFirst();
    }
  }

  @Test
  void samplesTheFamiliesOfALaterStageAndKeepsTheStagesSentBeforeItWhenOneFails()
      throws IOException {
    // Planned with the chest's block pack locked, so the plan does not block, and applied without
    // it, so the chest family has no payload to sample.
    files.write("ae.lock", Files.readString(CHESTS.resolve("ae.lock")));
    Path jar = CHEST_COMPONENTS.resolve(chestJarName());
    Files.createDirectories(site.resolve(jar).getParent());
    Files.copy(CHESTS.resolve(jar), site.resolve(jar));
    files.write(
        "floor.ae", FLOOR.replace("[1, 0, 0]", "[0, 0, 0]").replace("BLOCK", "minecraft:stone"));
    files.write(
        "chest.ae",
        FLOOR.replace("floor", "chest").replace("BLOCK", "minecraft:chest").replace("[0", "[1"));
    plans.stage = OptionalInt.of(1);
    planId = plans.publish();

    assertEquals(2, files.readPlan(planId).staging().orElseThrow().stages().size());

    Files.delete(site.resolve("ae.lock"));
    Files.delete(site.resolve(jar));

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // The first stage holds no payload block and is sent. The second holds the chest, which is
      // sampled when its stage is reached, and its refusal keeps the stage already sent.
      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(List.of(new ApplyOutcome.Sent(0, id(1), "receipts/" + id(1), 1)), staged.sent());
      assertEquals(List.of("AE6013 no_family"), described(staged.findings()));
      assertEquals(1, sandbox.posted().size());
    }
  }

  @Test
  void checksWhereTheStagesStandBeforeItReadsTheOwnershipIndex() throws IOException {
    planId = plans.planInTwoStages();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728004)));

      assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // Every stage is applied and the index file of the plan's chunk is unreadable, so each check
      // refuses the plan and the one that runs first names the refusal.
      Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"), new byte[] {1, 2, 3});

      assertEquals(
          List.of("AE5002 applied"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
    }
  }

  // The tick after which a request body expires.
  private static long notAfterTickOf(byte[] body) {
    var request = assertInstanceOf(Parsed.Accepted.class, TransactionRequest.read(body)).value();

    return ((TransactionRequest) request).notAfterTick();
  }

  // The positions of the cells of the units of a request body, in order.
  private static List<Position> positionsOf(byte[] body) {
    var request = assertInstanceOf(Parsed.Accepted.class, TransactionRequest.read(body)).value();

    var positions = new ArrayList<Position>();
    for (List<Cell> unit : ((TransactionRequest) request).units()) {
      unit.forEach(cell -> positions.add(cell.at()));
    }

    return positions;
  }

  @Test
  void stopsAtTheFirstStageThatDoesNotEndDoneAndAnApplyAgainResumesThere() throws IOException {
    planId = plans.planInTwoStages();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      var failure = new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0);

      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 0, new Progress.Queued()));
      sandbox.on(
          ApplyReplies.lookupRoute(planId + ":" + id(2)),
          ApplyReplies.state(
              planId + ":" + id(2), 1, 200, 0, new Progress.Failed(failure, 1728004, List.of())));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // The first stage is applied and merged, the second ended failed, and no
      // third request was made.
      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(List.of(new ApplyOutcome.Sent(0, id(1), "receipts/" + id(1), 1)), staged.sent());
      assertEquals(List.of("AE6007 expectation_failed"), described(staged.findings()));
      assertEquals(2, sandbox.posted().size());
      assertTrue(files.receipt(id(2)).contains("\"state\":\"failed\""));
      assertEquals(
          List.of(IndexRecord.live(new Position(0, 0, 0), 1, 1, 1)),
          IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    }

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(1728010)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // The stage whose latest receipt failed is sent again from the first stage
      // that is not applied, in a new receipt, and the stage that is applied is not.
      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(List.of(new ApplyOutcome.Sent(1, id(3), "receipts/" + id(3), 1)), staged.sent());
      assertEquals(1, sandbox.posted().size());
      assertEquals(List.of(new Position(1, 0, 0)), positionsOf(sandbox.posted().get(0)));
      assertTrue(files.receipt(id(3)).contains("\"stage\":1"));
      assertEquals(
          List.of(
              IndexRecord.live(new Position(0, 0, 0), 1, 1, 1),
              IndexRecord.live(new Position(1, 0, 0), 1, 1, 3)),
          IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    }
  }

  @Test
  void refusesAStageAppliedPastAnUnappliedOneBeforeAnyRequestThatChangesTheServer()
      throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 0, false);
    receipts.stageReceipt(planId, 1, true);

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(1728003)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // A stage after the first one that is not applied is applied.
      assertEquals(List.of("AE5002 stage_order"), refusal(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);

      assertEquals("The plan " + planId + " cannot be applied: stage_order.", finding.message());
      assertEquals(List.of(), sandbox.posted());
      assertEquals(List.of(), sandbox.puts());
      assertEquals(0, count(sandbox, "GET /v1/registry"));
      assertFalse(Files.exists(site.resolve("receipts/" + id(3))));
    }
  }

  @Test
  void refusesAStagedPlanWhoseEveryStageIsApplied() throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 0, true);
    receipts.stageReceipt(planId, 1, true);

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(1728003)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // Every stage is applied.
      assertEquals(List.of("AE5002 applied"), refusal(outcome));
      assertEquals(List.of(), sandbox.posted());
      assertEquals(List.of(), sandbox.puts());
      assertFalse(Files.exists(site.resolve("receipts/" + id(3))));
    }
  }

  // Applies the staged plan to the live server, whose two stages the next two receipts end done,
  // and returns the stages sent, after checking that the sandbox received nothing.
  private List<ApplyOutcome.Sent> appliedLive() throws IOException {
    new ApplyReview(files).noted(planId, "an image");

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.liveServers(sandbox, live);
      live.on("GET /v1/info", ApplyReplies.info(1728000, ApplyReplies.SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(1728003)),
              ApplyReplies.state(planId + ":" + id(4), 1, 202, 1, new Progress.Done(1728004)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(List.of(), staged.findings());
      assertEquals(2, live.posted().size());
      assertEquals(List.of(), sandbox.requests());

      return staged.sent();
    }
  }

  @Test
  void sendsEveryStageToAServerWhenAnotherServerHasAppliedThemAll() throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 0, true);
    receipts.stageReceipt(planId, 1, true);

    // The sandbox's receipts do not make the plan applied on the live server.
    assertEquals(
        List.of(
            new ApplyOutcome.Sent(0, id(3), "receipts/" + id(3), 1),
            new ApplyOutcome.Sent(1, id(4), "receipts/" + id(4), 1)),
        appliedLive());
  }

  @Test
  void startsAtTheFirstStageOnAServerWhenAnotherServerStoppedAtTheSecond() throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 0, true);
    receipts.stageReceipt(planId, 1, false);

    // The sandbox applied the first stage and failed the second, and the live server has neither.
    assertEquals(
        List.of(
            new ApplyOutcome.Sent(0, id(3), "receipts/" + id(3), 1),
            new ApplyOutcome.Sent(1, id(4), "receipts/" + id(4), 1)),
        appliedLive());
  }

  @Test
  void sendsEveryStageToTheSandboxWhenTheLiveServerHasAppliedThemAll() throws IOException {
    planId = plans.planInTwoStages();
    new ApplyReview(files).noted(planId, "an image");

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.liveServers(sandbox, live);
      for (ScriptedMod mod : List.of(sandbox, live)) {
        mod.on("GET /v1/info", ApplyReplies.info(1728000, ApplyReplies.SETTINGS))
            .on("GET /v1/registry", answer(plans.registry));
      }
      live.on(
          "POST /v1/transactions",
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728004)));
      sandbox.on(
          "POST /v1/transactions",
          ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(1728005)),
          ApplyReplies.state(planId + ":" + id(4), 1, 202, 1, new Progress.Done(1728006)));

      assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, "live", ApplyMode.APPLY));
      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // The live server's finished stages are the later receipts of both stages, and the sandbox
      // holds neither stage, so the sandbox is not refused as applied.
      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(
          List.of(
              new ApplyOutcome.Sent(0, id(3), "receipts/" + id(3), 1),
              new ApplyOutcome.Sent(1, id(4), "receipts/" + id(4), 1)),
          staged.sent());
      assertEquals(2, sandbox.posted().size());
    }
  }

  @Test
  void leavesAnotherServersStageAppliedPastAnUnappliedOneOutOfTheOrderCheck() throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 0, false);
    receipts.stageReceipt(planId, 1, true);

    // The sandbox's second stage is applied past its first, which would be `stage_order` there.
    assertEquals(
        List.of(
            new ApplyOutcome.Sent(0, id(3), "receipts/" + id(3), 1),
            new ApplyOutcome.Sent(1, id(4), "receipts/" + id(4), 1)),
        appliedLive());
  }

  @Test
  void readsAndKeepsTheConfirmCellsOfTheFirstStageAlone() throws IOException {
    // The floor of three cells adopts the stone at [0, 0, 0] and writes the two cells after it,
    // one to a stage.
    files.write(
        "floor.ae",
        FLOOR
            .replace("[1, 0, 0]", "[2, 0, 0]")
            .replace("BLOCK\"", "minecraft:stone\"\n  adopt = in_place"));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(STONE, AIR),
            List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 256 * 16 - 1)));

    plans.stage = OptionalInt.of(1);
    planId = plans.publish(snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));

    var plan = files.readPlan(planId);

    assertEquals(2, plan.staging().orElseThrow().stages().size());
    assertEquals(1, plan.cells().confirms().size());

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728004)));
      sandbox.on(
          "GET /v1/snapshot",
          answer(
              snapshotOf(
                  new Snapshot.Area(0, 0, 1, 1), List.of(layered(new ChunkPos(0, 0), STONE)))));

      assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // The confirm cells are read once, for the first stage, and only
      // its receipt keeps their chunks.
      assertEquals(1, count(sandbox, "GET /v1/snapshot"));
      assertTrue(files.receipt(id(1)).startsWith("{\"confirm_chunks\":[[0,0]],"));
      assertFalse(files.receipt(id(2)).contains("confirm_chunks"));
      // The first stage's merge records the confirm cell, and the second the cell
      // it writes.
      assertEquals(
          List.of(
              IndexRecord.live(new Position(0, 0, 0), 1, 1, 1),
              IndexRecord.live(new Position(1, 0, 0), 1, 1, 1),
              IndexRecord.live(new Position(2, 0, 0), 1, 1, 2)),
          IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    }
  }

  @Test
  void aStageKeepsAsSupportsTheCellsOutsideItsOwnRequestItsBlocksStandOn() throws IOException {
    // Short grass at [0, 1, 0] stands on the stone at [0, 0, 0], which is a cell of the plan.
    files.write(
        "grass.ae",
        FLOOR
            .replace("floor", "grass")
            .replace("BLOCK", "minecraft:grass")
            .replace("[0, 0, 0]", "[0, 1, 0]")
            .replace("[1, 0, 0]", "[0, 1, 0]"));

    plans.stage = OptionalInt.of(1);
    planId = plans.publish();

    var plan = files.readPlan(planId);

    // The plan as a whole has no support outside its cells, and the stage of the
    // grass has the stone's cell as one, though another stage writes it.
    assertEquals(List.of(), plan.supports().whole());

    var found = new ArrayList<List<Position>>();
    for (int i = 0; i < plan.staging().orElseThrow().stages().size(); i++) {
      found.add(plan.stage(i).supports().whole());
    }

    assertEquals(1, found.stream().filter(supports -> !supports.isEmpty()).count());
    assertTrue(found.contains(List.of(new Position(0, 0, 0))));
  }

  @Test
  void mergesADoneStageReceiptWithoutIndexIntoTheIndexWithItsCellsAlone() throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 1, true);

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728003)));
      sandbox.on(
          ApplyReplies.lookupRoute(planId + ":" + id(2)),
          ApplyReplies.state(planId + ":" + id(2), 1, 200, 1, new Progress.Done(1728003)));

      // Reconciliation merges the stage of the receipt, whichever stage it is.
      assertEquals(
          List.of("AE5002 stage_order"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertEquals(
          List.of(IndexRecord.live(new Position(1, 0, 0), 1, 1, 1)),
          IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    }
  }

  @Test
  void refusesAStagedPlanThatBlocksAsBlockingFirst() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      plans.stage = OptionalInt.of(1);
      planId = plans.plan("minecraft:chest");

      var plan = files.readPlan(planId);

      assertTrue(plan.blocking());
      assertTrue(plan.staging().isPresent());

      // A plan that blocks is refused as blocking first.
      assertEquals(
          List.of("AE5002 blocking"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
    }
  }

  @Test
  void refusesAStagedPlanWithNoUnitAsEmptyFirst() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      Files.delete(site.resolve("floor.ae"));
      plans.stage = OptionalInt.of(1);
      planId = plans.publish();

      assertTrue(files.readPlan(planId).staging().isPresent());

      // A plan with no unit is refused as empty first.
      assertEquals(
          List.of("AE5002 empty"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
    }
  }
}
