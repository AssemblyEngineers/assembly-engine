package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.lookupRoute;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyReplies.stateOfABody;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins submission bytes, request identity, and receipt state after refused or invalid answers.
class ApplySubmissionTest {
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
  void sendsTheBytesOfRequestJsonAsTheBodyOfTheSubmission() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      byte[] stored = Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json"));

      assertEquals(1, sandbox.posted().size());
      assertArrayEquals(stored, sandbox.posted().get(0));
    }
  }

  @Test
  void refusesAStateThatCountsOtherCellsThanTheRequestAndLeavesTheNextApplyFree()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // The request holds 2 cells.
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 3, 202, 3, new Progress.Done(2)));

      assertEquals(
          List.of("AE6005 invalid_members"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt("r-000000000001").endsWith("\"state\":\"prepared\"}"));

      // A receipt whose result the store's reader would refuse would wedge this
      // apply. The prepared receipt is reconciled by its lookup instead.
      sandbox
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              ApplyReplies.state(planId + ":" + id(1), 2, 200, 2, new Progress.Done(3)))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(4)));

      assertEquals(
          new ApplyOutcome.Applied(planId, id(2), "receipts/" + id(2), 2),
          assertInstanceOf(
              ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY)));
      assertTrue(files.receipt(id(1)).contains("\"state\":\"done\""));
      assertTrue(files.receipt(id(2)).contains("\"state\":\"done\""));
    }
  }

  @Test
  void refusesAStateForAnotherKeyOfTheSameLengthAndLeavesTheReceiptPrepared() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      Reply other = ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(2));

      assertEquals((planId + ":" + id(1)).length(), (planId + ":" + id(2)).length());

      servers.agreeing(plans.registry, sandbox, live, other);

      assertEquals(
          List.of("AE6005 invalid_members"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt("r-000000000001").endsWith("\"state\":\"prepared\"}"));
    }
  }

  @Test
  void leavesTheReceiptPreparedWhenALookupOfTheTransactionIsNotAnswered200() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()));
      sandbox.on(
          lookupRoute(planId + ":" + id(1)), refusal(500, RefusalCode.FAULT, "The mod broke."));

      assertEquals(
          List.of("AE6001 fault"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));

      // The next apply reconciles the first receipt as done. The route is not scripted for the
      // second receipt's key, so its lookup is a bare 404.
      sandbox
          .on(
              ApplyReplies.lookupRoute(planId + ":" + id(1)),
              ApplyReplies.state(planId + ":" + id(1), 2, 200, 2, new Progress.Done(3)))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 0, new Progress.Queued()));

      assertEquals(
          List.of("AE6005 unexpected_status"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt(id(2)).endsWith("\"state\":\"prepared\"}"));
    }
  }

  @Test
  void failsTheReceiptForEachRefusalThatReservesNoKey() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()));
      // The seven refusals that reserve no key and that a plan transaction can get.
      List<RefusalCode> codes =
          List.of(
              RefusalCode.REQUEST_EXPIRED,
              RefusalCode.INVALID_CELLS,
              RefusalCode.PROTECTED,
              RefusalCode.SCRATCH_REGION,
              RefusalCode.CHUNK_UNAVAILABLE,
              RefusalCode.TRANSACTION_ACTIVE,
              RefusalCode.INVALID_MEMBERS);

      for (int i = 0; i < codes.size(); i++) {
        RefusalCode code = codes.get(i);
        String name = code.name().toLowerCase(Locale.ROOT);

        sandbox.on("POST /v1/transactions", refusal(code.status(), code, "Refused."));

        assertEquals(
            List.of("AE6006 " + name),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            name);

        String receipt = files.receipt(id(i + 1));

        assertTrue(receipt.endsWith("\"state\":\"failed\"}"), name);
        assertFalse(receipt.contains("result"), name);
      }
    }
  }

  @Test
  void failsTheReceiptWithNoResultWhenItsKeyWasUsedByAnotherBody() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          refusal(409, RefusalCode.KEY_USED, "The key belongs to another body."));

      // The key holds a body this receipt did not send, so its own request was never applied and
      // never will be: the receipt is failed and blocks nothing.
      assertEquals(
          List.of("AE6006 key_used"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      String receipt = files.receipt("r-000000000001");

      assertTrue(receipt.endsWith("\"state\":\"failed\"}"));
      assertFalse(receipt.contains("result"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
      assertInstanceOf(Reading.Accepted.class, new ReceiptStore(site).read());
    }
  }

  @Test
  void leavesTheReceiptPreparedForARefusalThatCanReserveAKey() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong."));

      assertEquals(
          List.of("AE6006 unauthorized"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      String receipt = files.receipt("r-000000000001");

      assertTrue(receipt.endsWith("\"state\":\"prepared\"}"));
      assertFalse(receipt.contains("result"));
    }
  }

  @Test
  void refusesAStateThatNamesAnotherBodyOrNoneAndLeavesTheReceiptPrepared() throws IOException {
    // A state for this key that names another body, or none, is not this request's.
    var another = new TransactionState.Request.Recorded("sha256:" + "1d".repeat(32));
    var none = new TransactionState.Request.Unrecorded();
    List<TransactionState.Request> requests = List.of(another, none);

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()));

      for (int i = 0; i < requests.size(); i++) {
        TransactionState.Request request = requests.get(i);
        String key = planId + ":" + id(i + 1);

        if (i > 0) {
          // The lookup by the next apply's reconciliation names another body too, and that fails
          // the earlier receipt with no result, which a submission's answer does not.
          sandbox.on(
              ApplyReplies.lookupRoute(planId + ":" + id(i)),
              stateOfABody(planId + ":" + id(i), 200, another, new Progress.Done(2)));
        }

        sandbox.on("POST /v1/transactions", stateOfABody(key, 202, request, new Progress.Done(2)));

        assertEquals(
            List.of("AE6005 invalid_members"),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            request.toString());

        assertTrue(
            files.receipt(id(i + 1)).endsWith("\"state\":\"prepared\"}"), request.toString());
      }

      assertTrue(files.receipt(id(1)).endsWith("\"server\":\"sandbox\",\"state\":\"failed\"}"));
      assertFalse(files.receipt(id(1)).contains("result"));
    }
  }

  @Test
  void refusesALookupThatNamesAnotherBodyAndLeavesTheReceiptPrepared() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()));
      var another = new TransactionState.Request.Recorded("sha256:" + "a".repeat(64));
      sandbox.on(
          lookupRoute(planId + ":" + id(1)),
          stateOfABody(planId + ":" + id(1), 200, another, new Progress.Done(2)));

      assertEquals(
          List.of("AE6005 invalid_members"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt(id(1)).endsWith("\"state\":\"prepared\"}"));
    }
  }

  @Test
  void leavesTheReceiptPreparedForAnAnswerWhoseStatusIsNotTheRefusalCodes() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // A refusal that reserves no key, sent with the status of a fault: the key's fate is unknown.
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          refusal(500, RefusalCode.REQUEST_EXPIRED, "The game time has passed."));

      assertEquals(
          List.of("AE6005 unexpected_status"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertTrue(files.receipt("r-000000000001").endsWith("\"state\":\"prepared\"}"));
    }
  }
}
