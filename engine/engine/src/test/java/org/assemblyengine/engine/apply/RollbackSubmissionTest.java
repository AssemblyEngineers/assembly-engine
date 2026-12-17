package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;
import static org.assemblyengine.engine.apply.RollbackReplies.state;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins rollback submission bytes, receipt transitions and retries against a scripted sync mod.
class RollbackSubmissionTest {
  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  @Test
  void sendsOneTransactionAndMovesTheRollbackToDoneAndTheAppliedReceiptToRolledBack()
      throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Queued(), 0)))
          .on(
              lookupRoute(key),
              reply(200, state(key, new Progress.Running(), 1)),
              reply(200, state(key, new Progress.Done(1728005), 3)));

      RollbackOutcome outcome = siteFiles.rollBack("r-000000000001");

      assertEquals(
          new RollbackOutcome.RolledBack(
              "r-000000000002", "r-000000000001", "receipts/r-000000000002", 3),
          outcome);
      // One submission, then a lookup until the end, and no second submission.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key",
              lookupRoute(key) + " Bearer sandbox-key",
              lookupRoute(key) + " Bearer sandbox-key"),
          sandbox.requests());
    }

    String rollback = receiptFiles.receipt("r-000000000002");

    assertTrue(rollback.contains("\"kind\":\"rollback\""));
    assertTrue(rollback.contains("\"rolls_back\":\"r-000000000001\""));
    assertTrue(rollback.contains("\"state\":\"done\""));
    // The rollback receipt records the server it was sent to.
    assertTrue(rollback.contains("\"server\":\"sandbox\""));
    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"rolled_back\"}"));
    // The request expires 600 ticks after the sandbox's last info, and it is the
    // first receipt's request reversed: the last unit first, and each unit's cells last first.
    String request =
        Files.readString(
            site.resolve("receipts/r-000000000002/request.json"), StandardCharsets.UTF_8);

    assertTrue(request.contains("\"not_after_tick\":1728600"));
    assertTrue(
        request.indexOf("\"at\":[2,0,0]") < request.indexOf("\"at\":[1,0,0]")
            && request.indexOf("\"at\":[1,0,0]") < request.indexOf("\"at\":[0,0,0]"));
    receiptFiles.assertStoreReads();
  }

  @Test
  void sendsTheBytesOfTheRollbackReceiptsRequestJsonAsTheBodyOfTheSubmission() throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Queued(), 0)))
          .on(lookupRoute(key), reply(200, state(key, new Progress.Done(1728005), 3)));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      byte[] stored = Files.readAllBytes(site.resolve("receipts/r-000000000002/request.json"));

      assertEquals(1, sandbox.posted().size());
      assertArrayEquals(stored, sandbox.posted().get(0));
    }
  }

  @Test
  void rollsBackWithNoPlanInTheSite() throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Done(2), 3)));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
    }

    // The site holds no plan, and a rollback needs none.
    assertFalse(Files.exists(site.resolve(".ae/plans")));
  }

  @Test
  void failsTheRollbackAndKeepsTheAppliedReceiptDoneWhenACellChangedSinceTheApply()
      throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      var failure =
          new Failure(
              FailureCode.EXPECTATION_FAILED,
              "A cell does not hold the content the transaction expects.",
              List.of(new Place.AtCell(new Position(1, 0, 0))),
              0);

      sandbox
          .on("GET /v1/info", info(1728000))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Queued(), 0)))
          .on(
              lookupRoute(key),
              reply(200, state(key, new Progress.Failed(failure, 1728001, List.of()), 0)));

      assertEquals(
          List.of("AE6007 expectation_failed"), refusal(siteFiles.rollBack("r-000000000001")));
    }

    String rollback = receiptFiles.receipt("r-000000000002");

    assertTrue(rollback.contains("\"state\":\"failed\""));
    assertTrue(rollback.contains("\"code\":\"expectation_failed\""));
    // The applied receipt is untouched, so the rollback can be retried.
    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
    receiptFiles.assertStoreReads();

    // A rollback that failed with a result blocks nothing, so a second one is sent.
    try (var retry = new ScriptedMod()) {
      siteFiles.servers(retry, Sandbox.YES);
      retry
          .on("GET /v1/info", info(1728100))
          .on(
              "POST /v1/transactions",
              reply(202, state(keyOf("r-000000000003"), new Progress.Done(1728101), 3)));

      assertEquals(
          new RollbackOutcome.RolledBack(
              "r-000000000003", "r-000000000001", "receipts/r-000000000003", 3),
          siteFiles.rollBack("r-000000000001"));
    }

    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"rolled_back\"}"));
    receiptFiles.assertStoreReads();
  }

  @Test
  void rollsBackAgainAfterAFailedRollbackWithANewReceiptAndAFreshKey() throws IOException {
    receiptFiles.appliedReceipt();
    String secondKey = keyOf("r-000000000003");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(
              "POST /v1/transactions",
              refusal(422, RefusalCode.REQUEST_EXPIRED, "The game time is past the last tick."));

      // A refusal that reserves no key fails the receipt with no result.
      assertEquals(
          List.of("AE6006 request_expired"), refusal(siteFiles.rollBack("r-000000000001")));

      assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"failed\"}"));
      assertFalse(receiptFiles.receipt("r-000000000002").contains("result"));

      sandbox.on("POST /v1/transactions", reply(202, state(secondKey, new Progress.Done(9), 3)));

      assertEquals(
          new RollbackOutcome.RolledBack(
              "r-000000000003", "r-000000000001", "receipts/r-000000000003", 3),
          siteFiles.rollBack("r-000000000001"));
    }

    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"rolled_back\"}"));
    receiptFiles.assertStoreReads();
  }

  @Test
  void failsTheRollbackWithNoResultWhenItsKeyWasUsedByAnotherBody() throws IOException {
    receiptFiles.appliedReceipt();

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(
              "POST /v1/transactions",
              refusal(409, RefusalCode.KEY_USED, "The key belongs to another body."));

      // The key was reserved for a body this receipt did not send, so its own request was not
      // applied, and a second rollback is not blocked by it.
      assertEquals(List.of("AE6006 key_used"), refusal(siteFiles.rollBack("r-000000000001")));

      assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"failed\"}"));
      assertFalse(receiptFiles.receipt("r-000000000002").contains("result"));
      assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void leavesTheRollbackPreparedWhenTheKeysFateIsUnknownAndTheNextRollbackSettlesItBeforeSending()
      throws IOException {
    receiptFiles.appliedReceipt();
    String secondKey = keyOf("r-000000000002");
    String thirdKey = keyOf("r-000000000003");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1))
          .on("POST /v1/transactions", refusal(500, RefusalCode.FAULT, "The mod broke."));

      assertEquals(List.of("AE6006 fault"), refusal(siteFiles.rollBack("r-000000000001")));

      assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"prepared\"}"));
      assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));

      // The mod has no record of the key and the request's last tick, 601 plus the 600 of
      // expiry, is not past: the request may still arrive, so the next rollback ends with `AE6014`
      // `not_expired` and sends no submission.
      sandbox
          .on(
              lookupRoute(secondKey),
              refusal(404, RefusalCode.TRANSACTION_UNKNOWN, "No such transaction."))
          .on("GET /v1/info", info(600));

      assertEquals(List.of("AE6014 not_expired"), refusal(siteFiles.rollBack("r-000000000001")));

      assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"prepared\"}"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());

      // Once the game time is past it, the receipt is failed with no result and the rollback goes
      // on as a new one.
      sandbox
          .on("GET /v1/info", info(602))
          .on("POST /v1/transactions", reply(202, state(thirdKey, new Progress.Done(603), 3)));

      assertEquals(
          new RollbackOutcome.RolledBack(
              "r-000000000003", "r-000000000001", "receipts/r-000000000003", 3),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(2, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }

    assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"failed\"}"));
    assertFalse(receiptFiles.receipt("r-000000000002").contains("\"result\""));
    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"rolled_back\"}"));
    assertEquals(0, IndexSites.view(site).recordCount());
    receiptFiles.assertStoreReads();
  }
}
