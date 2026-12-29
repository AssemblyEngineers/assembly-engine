package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.SETTINGS;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.info;
import static org.assemblyengine.engine.apply.ApplyReplies.placed;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.stateOfABody;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins receipt reconciliation: lookup, expiry, merge, rollback and refusal order.
class ApplyReconciliationTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;
  private ApplyReview review;
  private ApplyReceipts receipts;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);
    review = new ApplyReview(files);
    receipts = new ApplyReceipts(files);
    planId = plans.plan("minecraft:stone");
  }

  // Applies the plan to a sandbox that answers the submission with a fault, so the receipt with
  // this number stays prepared. The sandbox's info has the tick 1, so the request's
  // last tick is 601.
  private void cutOff(ScriptedMod sandbox, ScriptedMod live, int number) throws IOException {
    servers.agreeing(
        plans.registry, sandbox, live, refusal(500, RefusalCode.FAULT, "The mod broke."));

    assertEquals(
        List.of("AE6006 fault"),
        refusal(ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY)));
    assertTrue(files.receipt(id(number)).endsWith("\"state\":\"prepared\"}"));
  }

  // The requests the mod received since it had received `before` of them.
  private static List<String> since(ScriptedMod mod, int before) {
    List<String> requests = mod.requests();
    return requests.subList(before, requests.size());
  }

  private String requestJson(int number) throws IOException {
    return Files.readString(
        site.resolve("receipts/" + id(number) + "/request.json"), StandardCharsets.UTF_8);
  }

  // Applies the plan to the named server of `servers.json`.
  private ApplyOutcome applyTo(String server) throws IOException {
    return ApplyRequests.apply(site, planId, server, ApplyMode.APPLY);
  }

  @Test
  void reconcilesAPreparedReceiptByItsLookupMergesItOnceAndExpiresTheNextRequestFromTheLastInfo()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      int before = sandbox.requests().size();
      sandbox
          .on("GET /v1/info", info(10, SETTINGS), info(20, SETTINGS))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              ApplyReplies.state(planId + ":" + id(1), 2, 200, 2, new Progress.Done(3)))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(21)));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(2), "receipts/" + id(2), 2),
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));

      // Step 2's info, then the expiry info and the lookup, each once, and the first request is
      // never sent again.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key",
              ApplyReplies.lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          since(sandbox, before));
      assertEquals(
          List.of(List.of("0.4.0"), List.of("0.4.0"), List.of(), List.of(), List.of(), List.of()),
          sandbox.protocols().subList(before, sandbox.protocols().size()));
      assertTrue(files.receipt(id(1)).contains("\"finished_tick\":3"));
      assertTrue(files.receipt(id(1)).contains("\"index\":{\"after\":\"sha256:"));
      // The expiry info is the last the target answered.
      assertTrue(requestJson(2).contains("\"not_after_tick\":620"));
    }
    // The first receipt is merged once, and the second retires its records.
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    assertInstanceOf(Reading.Accepted.class, new ReceiptStore(site).read());
  }

  @Test
  void looksUpAPreparedReceiptOnTheServerItNamesAndNotOnTheTarget() throws IOException {
    try (var sandbox = new ScriptedMod();
        var scratch = new ScriptedMod();
        var live = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]},
            "scratch": {"key": "scratch-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), sandbox.port(), scratch.port()));
      live.on("GET /v1/info", info(1, SETTINGS));
      scratch
          .on("GET /v1/info", info(1, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on("POST /v1/transactions", refusal(500, RefusalCode.FAULT, "The mod broke."));
      sandbox
          .on("GET /v1/info", info(1, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(2)));

      assertEquals(List.of("AE6006 fault"), refusal(applyTo("scratch")));
      assertTrue(files.receipt(id(1)).contains("\"server\":\"scratch\""));

      int before = scratch.requests().size();
      int liveBefore = live.requests().size();
      // Past the request's last tick, the mod that would hold the transaction does not know it.
      scratch
          .on("GET /v1/info", info(700, SETTINGS))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              refusal(404, RefusalCode.TRANSACTION_UNKNOWN, "No transaction has this id."));

      assertInstanceOf(ApplyOutcome.Applied.class, applyTo("sandbox"));

      assertEquals(
          List.of(
              "GET /v1/info Bearer scratch-key",
              ApplyReplies.lookupRoute(planId + ":" + id(1)) + " Bearer scratch-key"),
          since(scratch, before));
      // A sandbox apply sends a server other than its target and its live server only the info and
      // the lookup of a receipt it reconciles: scratch got those two
      // and nothing else, and the live server got its one info.
      assertEquals(List.of("GET /v1/info Bearer live-key"), since(live, liveBefore));
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests());
      // The client treats the transaction as failed.
      assertTrue(files.receipt(id(1)).endsWith("\"server\":\"scratch\",\"state\":\"failed\"}"));
      assertFalse(files.receipt(id(1)).contains("result"));
      // Another server's info is no expiry info of the target.
      assertTrue(requestJson(2).contains("\"not_after_tick\":601"));
      assertTrue(files.receipt(id(2)).contains("\"server\":\"sandbox\""));
    }
  }

  @Test
  void aLiveApplyReconcilesASandboxReceiptWithTheInfoAndLookupOfItsServerAndNothingElse()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      int sandboxBefore = sandbox.requests().size();
      int liveBefore = live.requests().size();
      // Past the request's last tick, the sandbox that would hold the transaction does not know it.
      sandbox
          .on("GET /v1/info", info(700, SETTINGS))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              refusal(404, RefusalCode.TRANSACTION_UNKNOWN, "No transaction has this id."));
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(1728001)));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(2), "receipts/" + id(2), 2),
          ApplyRequests.apply(site, planId, "live", ApplyMode.APPLY));

      // A live apply sends the server of a receipt it reconciles that receipt's expiry info and
      // lookup, each once, and nothing else.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              ApplyReplies.lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key"),
          since(sandbox, sandboxBefore));
      // The target gets the requests of a live apply and none for the receipt of another server.
      assertEquals(
          List.of(
              "GET /v1/info Bearer live-key",
              "GET /v1/registry Bearer live-key",
              "PUT /v1/protections Bearer live-key",
              "POST /v1/transactions Bearer live-key"),
          since(live, liveBefore));
      assertTrue(files.receipt(id(1)).endsWith("\"server\":\"sandbox\",\"state\":\"failed\"}"));
      assertTrue(files.receipt(id(2)).contains("\"server\":\"live\""));
    }
  }

  @Test
  void refusesWhileTheLookupFindsTheTransactionOnItsWayAndSendsNothingElse() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      int before = sandbox.requests().size();
      var failure = new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0);
      for (Progress progress :
          List.of(new Progress.Queued(), new Progress.Running(), new Progress.Restoring(failure))) {
        sandbox.on(
            ApplyReplies.lookupRoute(planId + ":" + id(1)),
            ApplyReplies.state(planId + ":" + id(1), 2, 200, 1, progress));

        ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

        assertEquals(List.of("AE6014 not_ended"), refusal(outcome), progress.toString());
        assertEquals(List.of("receipts/" + id(1)), placed(outcome));
        Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
        assertEquals(id(1), ((Finding.Named) finding).name());
        assertEquals(
            List.of(
                "GET /v1/info Bearer sandbox-key",
                "GET /v1/info Bearer sandbox-key",
                ApplyReplies.lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key"),
            since(sandbox, before));

        before = sandbox.requests().size();
      }
      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));
      assertFalse(Files.exists(site.resolve("receipts/" + id(2))));
      assertFalse(Files.exists(site.resolve("index")));
    }
  }

  @Test
  void refusesAnUnknownTransactionUntilTheRequestsLastTickHasPassedAndThenFailsTheReceipt()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      sandbox
          .on("GET /v1/info", info(601, SETTINGS))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              refusal(404, RefusalCode.TRANSACTION_UNKNOWN, "No transaction has this id."))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(603)));

      // The mod accepts a request until its last tick, so a 404 then may precede the request.
      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6014 not_expired"), refusal(outcome));
      assertEquals(List.of("receipts/" + id(1)), placed(outcome));
      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));

      sandbox.on("GET /v1/info", info(602, SETTINGS));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(2), "receipts/" + id(2), 2),
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"failed\"}"));
      assertFalse(files.receipt(id(1)).contains("result"));
    }
  }

  @Test
  void refusesALookupWhoseStateNamesNoRequestOrIsNotAStateOfTheReceiptsKeyAndCells()
      throws IOException {
    var unrecorded = new TransactionState.Request.Unrecorded();
    var recorded = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    Map<String, Reply> answers = new LinkedHashMap<>();
    // A state with no `request` cannot tell this request from another.
    answers.put(
        "unrecorded", stateOfABody(planId + ":" + id(1), 200, unrecorded, new Progress.Done(2)));
    answers.put(
        "another key", stateOfABody(planId + ":" + id(2), 200, recorded, new Progress.Done(2)));
    answers.put(
        "other cells",
        new Reply(
            200,
            new String(
                new TransactionState(planId + ":" + id(1), recorded, 3, 3, new Progress.Done(2))
                    .toBytes(),
                StandardCharsets.UTF_8)));
    answers.put("not a state", new Reply(200, "{}"));

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      for (var answer : answers.entrySet()) {
        sandbox.on(ApplyReplies.lookupRoute(planId + ":" + id(1)), answer.getValue());

        ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

        assertEquals(List.of("AE6005 invalid_members"), refusal(outcome), answer.getKey());
        assertEquals(List.of("receipts/" + id(1)), placed(outcome), answer.getKey());
        assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"), answer.getKey());
      }
    }
  }

  @Test
  void reportsTheProtocolAtThePreparedReceiptBeforeItsLookup() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      String prepared = files.receipt(id(1));
      for (var rejected : ApplyReplies.rejectedProtocols().entrySet()) {
        int before = sandbox.requests().size();
        sandbox.on("GET /v1/info", info(1, SETTINGS), rejected.getValue());
        var outcome = applyTo("sandbox");
        assertEquals(List.of(rejected.getKey()), refusal(outcome));
        assertEquals(List.of("receipts/" + id(1)), placed(outcome));
        assertEquals(prepared, files.receipt(id(1)));
        assertEquals(
            List.of("GET /v1/info Bearer sandbox-key", "GET /v1/info Bearer sandbox-key"),
            since(sandbox, before));
      }
    }
  }

  @Test
  void refusesAnExpiryInfoOrALookupTheReceiptsServerRefusesPlacedAtTheReceipt() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      int before = sandbox.requests().size();
      sandbox.on(
          "GET /v1/info",
          info(1, SETTINGS),
          refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong."));

      // No lookup follows a refused expiry info.
      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6001 unauthorized"), refusal(outcome));
      assertEquals(List.of("receipts/" + id(1)), placed(outcome));
      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/info Bearer sandbox-key"),
          since(sandbox, before));

      sandbox
          .on("GET /v1/info", info(1, SETTINGS))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              refusal(500, RefusalCode.FAULT, "The mod broke."));

      ApplyOutcome fault = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6001 fault"), refusal(fault));
      assertEquals(List.of("receipts/" + id(1)), placed(fault));

      sandbox.on(
          ApplyReplies.lookupRoute(planId + ":" + id(1)),
          refusal(500, RefusalCode.UNAUTHORIZED, "The key is wrong."));

      assertEquals(
          List.of("AE6005 unexpected_status"),
          refusal(ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));

      sandbox.on(ApplyReplies.lookupRoute(planId + ":" + id(1)), new Reply(404, ""));

      assertEquals(
          List.of("AE6005 unexpected_status"),
          refusal(ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));
    }
  }

  @Test
  void refusesAReceiptWhoseServerServersJsonDoesNotNameBeforeAnyRequestForIt() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      cutOff(sandbox, live, 1);
      // The same mod, now under another name, so the receipt's `sandbox` names no server.
      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "rehearsal": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), sandbox.port()));
      int before = sandbox.requests().size();

      ApplyOutcome outcome = applyTo("rehearsal");

      assertEquals(List.of("AE8002 unknown"), refusal(outcome));
      assertEquals(List.of("servers.json"), placed(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals("sandbox", ((Finding.Named) finding).name());
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), since(sandbox, before));
      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));
    }
  }

  @Test
  void mergesADoneReceiptWithoutIndexWithNoRequestForIt() throws IOException {
    IndexSites.done(site, planId, receipts.planRequest(planId, planId));
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(3)));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(2), "receipts/" + id(2), 2),
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));

      // A done receipt needs no lookup, only its merge.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests());
    }
    assertTrue(files.receipt(id(1)).contains("\"index\":{\"after\":\"sha256:"));
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
  }

  @Test
  void refusesADoneReceiptWithoutIndexWhosePlanTheSiteDoesNotHold() throws IOException {
    String gone = "p-0000000000000000";
    IndexSites.done(site, gone, receipts.planRequest(planId, gone));
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(3)));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5006 unknown"), refusal(outcome));
      assertEquals(List.of(".ae/plans/" + gone), placed(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals(gone, ((Finding.Named) finding).name());
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
    }
    assertFalse(files.receipt(id(1)).contains("\"index\""));
    assertFalse(Files.exists(site.resolve("receipts/" + id(2))));
  }

  @Test
  void refusesADoneReceiptWithoutIndexWhosePlanTheReaderRefusesWithItsCause() throws IOException {
    String damaged = "p-1111111111111111";
    DamagedPlans.put(site, damaged);
    IndexSites.done(site, damaged, receipts.planRequest(planId, damaged));
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(3)));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5006 invalid_members"), refusal(outcome));
      assertEquals(List.of(".ae/plans/" + damaged), placed(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().get(0);
      assertEquals(damaged, ((Finding.Named) finding).name());
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
    }
    assertFalse(files.receipt(id(1)).contains("\"index\""));
  }

  // Writes the first receipt of the store, done and without index, with the units given, of the
  // stage given or of none.
  private void doneReceiptWithoutIndex(OptionalInt stage, List<List<Cell>> units)
      throws IOException {
    doneReceiptWithoutIndex(stage, units, files.readPlan(planId).dimension());
  }

  private void doneReceiptWithoutIndex(OptionalInt stage, List<List<Cell>> units, String dimension)
      throws IOException {
    var store = new ReceiptStore(site);
    ReceiptStore.RequestBuilder builder =
        id -> new TransactionRequest(planId + ":" + id, dimension, 1000, Map.of(), units);
    StoredReceipt prepared =
        stage.isPresent()
            ? store.prepareStage(
                new ReceiptStore.ApplyInputs(
                    planId, "sandbox", List.of(), List.of(), List.of(), Optional.empty()),
                stage.getAsInt(),
                new ReceiptStore.Review(Optional.empty()),
                builder)
            : store.prepare(planId, "sandbox", List.of(), builder);
    var recorded = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();
    var state =
        new TransactionState(
            prepared.sentRequest().key(), recorded, cells, cells, new Progress.Done(2));

    store.complete(prepared, new StoredReceipt.Status.Done(state));
  }

  private void assertWrongPlan() throws IOException {
    assertWrongPlan(ApplyMode.APPLY);
  }

  // A plan mismatch must stop both reconciliation and a dry run before they proceed with apply.
  private void assertWrongPlan(ApplyMode mode) throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(3)));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", mode);

      assertEquals(List.of("AE6014 wrong_plan"), refusal(outcome));
      assertEquals(List.of("receipts/" + id(1)), placed(outcome));
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
    }
    assertFalse(files.receipt(id(1)).contains("\"index\""));
    assertFalse(Files.exists(site.resolve("receipts/" + id(2))));
    assertFalse(Files.exists(site.resolve("index/manifest.json")));
  }

  @Test
  void aDryRunCountsAPreparedStageReceiptAsNotAppliedAndReconcilesNothing() throws IOException {
    planId = plans.planInTwoStages();
    receipts.stageReceipt(planId, 0, true);
    var plan = files.readPlan(planId);
    PlanReading.Request second = plan.stage(1);
    new ReceiptStore(site)
        .prepareStage(
            new ReceiptStore.ApplyInputs(
                planId, "sandbox", List.of(), List.of(), second.supports(), Optional.empty()),
            1,
            new ReceiptStore.Review(Optional.empty()),
            id ->
                new TransactionRequest(
                    planId + ":" + id, second.dimension(), 1000, Map.of(), second.cells().units()));
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(3)));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.DRY_RUN);

      // The prepared receipt would be settled `done` by the apply, which then refuses
      // the plan as applied, and the dry run, which settles nothing, counts the stage as not
      // applied.
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), outcome);
      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
          sandbox.requests());
    }
    assertTrue(files.receipt(id(2)).contains("\"state\":\"prepared\""));
  }

  @Test
  void refusesADoneStageReceiptWhoseStageThePlanDoesNotHaveAsWrongPlan() throws IOException {
    planId = plans.planInTwoStages();
    var plan = files.readPlan(planId);
    // The plan has stages 0 and 1, so the first stage it lacks is 2.
    doneReceiptWithoutIndex(OptionalInt.of(2), plan.stage(0).cells().units());

    assertWrongPlan();
  }

  @Test
  void refusesADoneStageReceiptOfAPlanWithNoStagesAsWrongPlan() throws IOException {
    var plan = files.readPlan(planId);

    assertTrue(plan.staging().isEmpty());

    doneReceiptWithoutIndex(OptionalInt.of(0), plan.cells().units());

    assertWrongPlan();
  }

  @Test
  void refusesADoneReceiptWithNoStageOfAStagedPlanAsWrongPlan() throws IOException {
    planId = plans.planInTwoStages();
    var plan = files.readPlan(planId);
    doneReceiptWithoutIndex(OptionalInt.empty(), plan.cells().units());

    assertWrongPlan();
  }

  @Test
  void refusesARequestInAnotherDimension() throws IOException {
    var units = files.readPlan(planId).cells().units();
    doneReceiptWithoutIndex(OptionalInt.empty(), units, "minecraft:the_nether");

    assertWrongPlan();
  }

  @Test
  void refusesARequestWithTheSameCellsInDifferentUnits() throws IOException {
    var units = files.readPlan(planId).cells().units();
    var cells = units.stream().flatMap(List::stream).toList();
    assertEquals(2, units.size());
    doneReceiptWithoutIndex(OptionalInt.empty(), List.of(cells));

    assertWrongPlan();
  }

  @Test
  void refusesARequestWithTheSameUnitsInDifferentOrder() throws IOException {
    var units = files.readPlan(planId).cells().units();
    assertEquals(2, units.size());
    doneReceiptWithoutIndex(OptionalInt.empty(), units.reversed());

    assertWrongPlan();
  }

  @Test
  void refusesARequestThatExpectsDifferentContentAtTheSameCell() throws IOException {
    planId = plans.planInTwoStages();
    Cell cell = files.readPlan(planId).stage(0).cells().units().getFirst().getFirst();
    doneReceiptWithoutIndex(
        OptionalInt.of(0), List.of(List.of(new Cell(cell.at(), cell.write(), cell.write()))));

    assertWrongPlan();
  }

  @Test
  void aDryRunDoesNotCountTheUnitsOfAnotherStageAsApplied() throws IOException {
    planId = plans.planInTwoStages();
    var second = files.readPlan(planId).stage(1);
    doneReceiptWithoutIndex(OptionalInt.of(0), second.cells().units());

    assertWrongPlan(ApplyMode.DRY_RUN);
  }

  @Test
  void unmergesTheReceiptADoneRollbackNamesAndMovesItToRolledBackFirst() throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));

    var store = new ReceiptStore(site);
    StoredReceipt applied =
        ((Reading.Accepted<List<StoredReceipt>>) store.read()).value().getFirst();
    // A rollback whose answer a stop cut off: prepared, and the receipt it names still done.
    StoredReceipt rollback = store.prepareRollback(applied, "sandbox", 1728600, Map.of());
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(3), 2, 202, 2, new Progress.Done(30)));
      var done =
          new TransactionState(
              planId + ":" + id(2),
              new TransactionState.Request.Recorded(rollback.requestFingerprint()),
              2,
              2,
              new Progress.Done(5));
      sandbox.on(
          ApplyReplies.lookupRoute(planId + ":" + id(2)),
          new Reply(200, new String(done.toBytes(), StandardCharsets.UTF_8)));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(3), "receipts/" + id(3), 2),
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));
    }
    // The unmerge leaves no record of the first apply, and the third
    // apply's merge is the only one in the index.
    assertTrue(files.receipt(id(1)).endsWith("\"state\":\"rolled_back\"}"));
    assertTrue(files.receipt(id(2)).contains("\"index\":{\"after\":\"sha256:"));
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 3),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 3)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    assertInstanceOf(Reading.Accepted.class, new ReceiptStore(site).read());
  }

  // The receipts of a site with two to reconcile: r1 is a done, merged apply, r2 a prepared apply
  // that a fault cut off, and r3 a prepared rollback of r1, written directly as a rollback whose
  // submission was lost leaves it. The sandbox is left scripted for the apply that follows,
  // answering step 2's info with the tick 10 and the
  // submission of that apply, receipt r4, with done.
  private List<StoredReceipt> twoToReconcile(ScriptedMod sandbox, ScriptedMod live)
      throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));
    cutOff(sandbox, live, 2);
    var store = new ReceiptStore(site);
    List<StoredReceipt> held = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
    store.prepareRollback(held.getFirst(), "sandbox", 601, Map.of());
    sandbox
        .on("GET /v1/info", info(10, SETTINGS))
        .on(
            "POST /v1/transactions",
            ApplyReplies.state(planId + ":" + id(4), 2, 202, 2, new Progress.Done(30)));

    return ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
  }

  // The lookup's answer for the receipt: its own state, with its request's fingerprint.
  private static Reply stateOf(StoredReceipt receipt, long written, Progress progress) {
    var request = new TransactionState.Request.Recorded(receipt.requestFingerprint());
    var state =
        new TransactionState(
            receipt.sentRequest().key(), request, receipt.request().cellCount(), written, progress);

    return new Reply(200, new String(state.toBytes(), StandardCharsets.UTF_8));
  }

  @Test
  void reconcilesTwoReceiptsOneAtATimeInAscendingOrderOfId() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      List<StoredReceipt> held = twoToReconcile(sandbox, live);

      assertEquals(List.of(id(1), id(2), id(3)), held.stream().map(StoredReceipt::id).toList());

      int before = sandbox.requests().size();
      // The apply r2 ends failed, so that it does not merge over the apply r1 that r3 rolls back.
      var failure = new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0);
      sandbox
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(2)),
              stateOf(held.get(1), 0, new Progress.Failed(failure, 5, List.of())))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(3)),
              stateOf(held.get(2), 2, new Progress.Done(6)));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(4), "receipts/" + id(4), 2),
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));

      // Each receipt is finished before the next starts: its info and its lookup, lower id first.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key",
              ApplyReplies.lookupRoute(planId + ":" + id(2)) + " Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key",
              ApplyReplies.lookupRoute(planId + ":" + id(3)) + " Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          since(sandbox, before));
    }
    assertTrue(files.receipt(id(1)).endsWith("\"state\":\"rolled_back\"}"));
    assertTrue(files.receipt(id(2)).contains("\"state\":\"failed\""));
    assertFalse(files.receipt(id(2)).contains("\"index\""));
    assertTrue(files.receipt(id(3)).contains("\"index\":{\"after\":\"sha256:"));
    assertInstanceOf(Reading.Accepted.class, new ReceiptStore(site).read());
  }

  @Test
  void sendsNoRequestForALaterReceiptWhenAnEarlierOneIsRefused() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      List<StoredReceipt> held = twoToReconcile(sandbox, live);
      int before = sandbox.requests().size();
      sandbox
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(2)),
              stateOf(held.get(1), 0, new Progress.Running()))
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(3)),
              stateOf(held.get(2), 2, new Progress.Done(6)));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6014 not_ended"), refusal(outcome));
      assertEquals(List.of("receipts/" + id(2)), placed(outcome));
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key",
              ApplyReplies.lookupRoute(planId + ":" + id(2)) + " Bearer sandbox-key"),
          since(sandbox, before));
    }
    // Neither receipt changed, and no receipt of its own was written.
    assertTrue(files.receipt(id(2)).endsWith("\"state\":\"prepared\"}"));
    assertTrue(files.receipt(id(3)).endsWith("\"state\":\"prepared\"}"));
    assertTrue(files.receipt(id(1)).endsWith("\"state\":\"done\"}"));
    assertFalse(Files.exists(site.resolve("receipts/" + id(4))));
  }
}
