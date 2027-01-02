package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyPlans.FLOOR;
import static org.assemblyengine.engine.apply.ApplyReplies.SETTINGS;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.info;
import static org.assemblyengine.engine.apply.ApplyReplies.lookupRoute;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins plan eligibility and the receipt published from each submission answer.
class ApplyEligibilityReceiptTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);

    planId = plans.plan("minecraft:stone");
  }

  @Test
  void recordsTheObservedSoilWithoutChangingThePlan() throws IOException {
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var dirt = new Content.Plain("minecraft:dirt", Map.of());
    planId = plans.publish(ground(grass), PlanData.registry().blocks());
    var plan = files.readPlan(planId);
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(3)));
      sandbox.on("GET /v1/snapshot", ApplyReplies.answer(ground(dirt)));
      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      var store = new ReceiptStore(site);
      var receipt = ((Outcome.Done<List<StoredReceipt>>) store.checked()).value().getFirst();
      assertTrue(ReceiptPlan.match(store, receipt, plan).isPresent());
      for (var unit : store.request(receipt).units()) {
        for (var cell : unit) {
          assertEquals(dirt, cell.expect());
          assertEquals(ApplySnapshots.STONE, cell.write());
        }
      }
      assertEquals(plan.cells(), files.readPlan(planId).cells());
      assertEquals(grass, plan.cells().units().getFirst().getFirst().expect());
    }
  }

  @Test
  void refusesAPlayerBlockBeforeSubmittingAndNamesIt() throws IOException {
    planId = plans.publish(ground(PlanData.DIRT), PlanData.registry().blocks());
    var placed = new Content.Plain("minecraft:oak_planks", Map.of());
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(plans.registry, sandbox, live);
      sandbox.on("GET /v1/snapshot", ApplyReplies.answer(ground(placed)));
      var refused =
          assertInstanceOf(
              ApplyOutcome.Refused.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      assertTrue(refused.findings().getFirst().message().contains("minecraft:oak_planks"));
      assertFalse(sandbox.requests().stream().anyMatch(r -> r.startsWith("POST ")));
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void aSecondRunReadsAgainAfterASettledFailure() throws IOException {
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var dirt = new Content.Plain("minecraft:dirt", Map.of());
    planId = plans.publish(ground(grass), PlanData.registry().blocks());
    var failure =
        new Failure(
            FailureCode.EXPECTATION_FAILED,
            "A cell changed.",
            List.of(new Place.AtCell(new Position(0, 0, 0))),
            0);
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 0, new Progress.Failed(failure, 3, List.of())));
      sandbox.on(
          "GET /v1/snapshot",
          ApplyReplies.answer(ground(grass)),
          ApplyReplies.answer(ground(dirt)));
      var refused =
          assertInstanceOf(
              ApplyOutcome.Refused.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      var message = refused.findings().getFirst().message();
      assertTrue(message.contains("minecraft:dirt"));
      assertTrue(message.contains("Run the same apply again"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
      assertTrue(files.receipt(id(1)).contains("\"state\":\"failed\""));
    }
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(4)));
      sandbox.on("GET /v1/snapshot", ApplyReplies.answer(ground(dirt)));
      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      var store = new ReceiptStore(site);
      var receipt = ((Outcome.Done<List<StoredReceipt>>) store.checked()).value().getLast();
      assertEquals(id(2), receipt.id());
      assertEquals(dirt, store.request(receipt).units().getFirst().getFirst().expect());
    }
  }

  private static Snapshot ground(Content content) {
    return ApplySnapshots.snapshotOf(
        new Snapshot.Area(0, 0, 1, 1),
        List.of(ApplySnapshots.layered(new ChunkPos(0, 0), content)));
  }

  @Test
  void aSkippedRestorationDoesNotAdviseApplyingAgain() throws IOException {
    var message = skippedRestoration(ground(ApplySnapshots.STONE));
    assertTrue(message.contains("minecraft:stone"));
  }

  @Test
  void aMissingChunkExplainsWhyTheObservedBlockIsUnknown() throws IOException {
    var missing =
        ApplySnapshots.snapshotOf(
            new Snapshot.Area(0, 0, 1, 1),
            List.of(new SnapshotChunk.Missing(new ChunkPos(0, 0), ChunkStatus.UNSAFE)));
    var message = skippedRestoration(missing);
    assertTrue(message.contains("The snapshot did not contain a readable block"));
  }

  private String skippedRestoration(Snapshot observed) throws IOException {
    var at = new Position(0, 0, 0);
    var failure =
        new Failure(
            FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(new Place.AtCell(at)), 0);
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 1, new Progress.Failed(failure, 3, List.of(at))));
      sandbox.on("GET /v1/snapshot", ApplyReplies.answer(observed));
      var refused =
          assertInstanceOf(
              ApplyOutcome.Refused.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      var message = refused.findings().getFirst().message();
      assertFalse(message.contains("Run the same apply again"));
      assertEquals(List.of("AE6007 expectation_failed", "AE6019 changed"), refusal(refused));
      return message;
    }
  }

  @Test
  void failsTheReceiptWhenTheModRefusesWithARefusalThatReservesNoKey() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1, SETTINGS))
          .on(
              "POST /v1/transactions",
              refusal(422, RefusalCode.REQUEST_EXPIRED, "The game time is past the last tick."));

      assertEquals(
          List.of("AE6006 request_expired"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt("r-000000000001").endsWith("\"state\":\"failed\"}"));
      assertFalse(files.receipt("r-000000000001").contains("result"));
    }
  }

  @Test
  void leavesTheReceiptPreparedAndSendsNothingAgainWhenTheKeysFateIsUnknown() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1, SETTINGS))
          .on("POST /v1/transactions", refusal(500, RefusalCode.FAULT, "The mod broke."));

      assertEquals(
          List.of("AE6006 fault"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt("r-000000000001").endsWith("\"state\":\"prepared\"}"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
  }

  @Test
  void leavesTheReceiptPreparedWhenTheModRefusesAUnitInTooManyChunks() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // `too_many_chunks` is not a refusal that reserves no key, so the key's fate is unknown.
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          refusal(422, RefusalCode.TOO_MANY_CHUNKS, "A unit lies in too many chunks."));

      assertEquals(
          List.of("AE6006 too_many_chunks"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt("r-000000000001").endsWith("\"state\":\"prepared\"}"));
    }
  }

  @Test
  void failsWithAnIoFailureAndWritesNoReceiptWhenTheSandboxCannotBeReached() throws IOException {
    // A mod that was closed leaves its port with nothing listening on it.
    var sandbox = new ScriptedMod();
    sandbox.close();

    try (var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));

      assertThrows(EngineIoException.class, () -> apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void completesTheReceiptAsFailedWithTheModsAnswerWhenTheTransactionFails() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      var failure =
          new Failure(
              FailureCode.EXPECTATION_FAILED,
              "A cell does not hold the content the transaction expects.",
              List.of(new Place.AtCell(new Position(0, 0, 0))),
              0);

      sandbox
          .on("GET /v1/info", info(1, SETTINGS))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()))
          .on(
              lookupRoute(planId + ":" + id(1)),
              state(
                  planId + ":" + id(1),
                  2,
                  200,
                  0,
                  new Progress.Failed(failure, 1728001, List.of())));

      var refused =
          assertInstanceOf(
              ApplyOutcome.Refused.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      assertEquals(List.of("AE6007 expectation_failed"), refusal(refused));
      var message = refused.findings().getFirst().message();
      assertTrue(message.contains("The current block could not be read."));
      assertTrue(message.contains("unexpected_status"));

      String receipt = files.receipt("r-000000000001");
      assertTrue(receipt.contains("\"state\":\"failed\""));
      assertTrue(receipt.contains("\"code\":\"expectation_failed\""));
    }
  }

  @Test
  void findsEachFailureOfTheTransactionByTheCauseOfItsOwnName() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox.on("GET /v1/info", info(1, SETTINGS));

      FailureCode[] codes = FailureCode.values();
      for (int i = 0; i < codes.length; i++) {
        String name = codes[i].name().toLowerCase(Locale.ROOT);
        var failure = new Failure(codes[i], "The transaction failed.", List.of(), 0);
        var failed = new Progress.Failed(failure, 1728001, List.of());
        // A failed receipt blocks nothing, so each code gets an apply and a key of its own.
        String key = planId + ":" + id(i + 1);

        sandbox
            .on("POST /v1/transactions", ApplyReplies.state(key, 2, 202, 0, new Progress.Queued()))
            .on(ApplyReplies.lookupRoute(key), ApplyReplies.state(key, 2, 200, 0, failed));

        // `AE6007` takes each code as the cause of the same name, so no two failures read alike.
        assertEquals(
            List.of("AE6007 " + name),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            name);
      }
    }
  }

  @Test
  void refusesABlockingPlanAndAPlanThatDoesNotExistBeforeAnyRequest() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      planId = plans.plan("minecraft:chest");

      assertEquals(
          List.of("AE5002 blocking"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      planId = "p-0000000000000000";

      assertEquals(
          List.of("AE5006 unknown"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void refusesAPlanTheReaderRefusesWithItsCauseBeforeAnyRequest() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      planId = "p-1111111111111111";
      DamagedPlans.put(site, planId);

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5006 invalid_members"), refusal(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals(planId, ((Finding.Named) finding).name());
      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void appliesThePlanAUniquePrefixOfItsIdNames() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      ApplyOutcome outcome =
          apply(site, planId.substring(0, "p-".length() + 3), "sandbox", ApplyMode.APPLY);

      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 2),
          outcome);
      assertEquals(1, sandbox.posted().size());
    }
  }

  @Test
  void refusesAPrefixThatMoreThanOnePlanHasBeforeAnyRequestAndWritesNothing() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      // A second directory with the same first digits. The prefix is refused before any file of
      // either plan is opened, so it needs no content.
      String other = planId.substring(0, "p-".length() + 3) + "0000000000000";
      Files.createDirectories(site.resolve(".ae/plans/" + other));
      String prefix = planId.substring(0, "p-".length() + 3);

      ApplyOutcome outcome = apply(site, prefix, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5006 ambiguous"), refusal(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals("The plan " + prefix + " cannot be read: ambiguous.", finding.message());
      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesAPrefixNoPlanHasAsUnknownNamingItAsGiven() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);

      ApplyOutcome outcome = apply(site, "p-0000", "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5006 unknown"), refusal(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals("The plan p-0000 cannot be read: unknown.", finding.message());
      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void appliesThePlanByItsFullIdBesideAStrayFileWithTheSameLeadingDigits() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
      files.write(".ae/plans/" + planId + ".zip", "an archive of the plan");

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 2),
          outcome);
      assertEquals(1, sandbox.posted().size());
    }
  }

  @Test
  void appliesThePlanByItsFullIdBesideADirectoryThatIsNotNamedByAPlanId() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
      Files.createDirectories(site.resolve(".ae/plans/" + planId + " copy"));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 2),
          outcome);
      assertEquals(1, sandbox.posted().size());
    }
  }

  @Test
  void refusesAPrefixOnlyAFileThatIsNotAPlanHasAsUnknownNamingItAsGiven() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      files.write(".ae/plans/p-0000 notes.txt", "notes");

      ApplyOutcome outcome = apply(site, "p-00", "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5006 unknown"), refusal(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals("The plan p-00 cannot be read: unknown.", finding.message());
      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void refusesAPlanWithNoUnitBeforeAnyRequestAndWritesNoReceipt() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      Files.delete(site.resolve("floor.ae"));
      planId = plans.publish();

      assertEquals(
          List.of("AE5002 empty"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesAPlanThatBlocksAndHoldsNoUnitAsBlocking() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      // A blocked element gets no cells, so the plan of a site with only a chest holds no unit
      // and both refusals apply; the plan is refused as blocking.
      planId = plans.plan("minecraft:chest");
      var plan = files.readPlan(planId);

      assertTrue(plan.blocking());
      assertTrue(plan.cells().units().isEmpty());

      assertEquals(
          List.of("AE5002 blocking"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void appliesAPlanOfOneUnit() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      files.write(
          "floor.ae", FLOOR.replace("BLOCK", "minecraft:stone").replace("[1, 0, 0]", "[0, 0, 0]"));
      planId = plans.publish();
      var plan = files.readPlan(planId);

      assertEquals(1, plan.cells().units().size());

      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()))
          .on(
              lookupRoute(planId + ":" + id(1)),
              ApplyReplies.state(planId + ":" + id(1), 1, 200, 1, new Progress.Done(1728003)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 1),
          assertInstanceOf(ApplyOutcome.Applied.class, outcome));
    }
  }

  @Test
  void refusesAStoreThatTheReaderRefusesWithoutWritingAReceiptOrSendingAnything()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox.on("GET /v1/info", info(1, SETTINGS));
      files.write("receipts/notes.txt", "x");

      assertEquals(
          List.of("AE6008 wrong_files"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      // The store is read for the index checks, before the protections check and the family check,
      // so nothing is published and no registry is asked for.
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
      assertTrue(sandbox.posted().isEmpty());
    }
  }
}
