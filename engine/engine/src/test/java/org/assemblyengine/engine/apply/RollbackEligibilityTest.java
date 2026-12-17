package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReceipts.SERVER;
import static org.assemblyengine.engine.apply.RollbackReceipts.done;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;
import static org.assemblyengine.engine.apply.RollbackReplies.state;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins receipt and server eligibility before a rollback sends its own request.
class RollbackEligibilityTest {
  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  @Test
  void refusesALiveTargetWithNoRecordOfTheRollbackBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.NO);

      assertEquals(List.of("AE6016 no_record"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
    }
  }

  @Test
  void refusesASandboxOnThePortOfAServerNotMarkedAsASandboxBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");

    try (var live = new ScriptedMod()) {
      siteFiles.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), live.port()));
      // Scripted so that a rollback that let the sandbox through would write the live world.
      live.on("GET /v1/info", info(1728000))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Done(1728001), 3)));

      RollbackOutcome outcome = siteFiles.rollBack("r-000000000001");

      assertEquals(List.of("AE6003 same_server"), refusal(outcome));

      var findings = assertInstanceOf(RollbackOutcome.Refused.class, outcome).findings();

      assertEquals(
          List.of("The server sandbox cannot take this apply: same_server."),
          findings.stream().map(Finding::message).toList());
      assertEquals(List.of(), live.requests());
      assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
      assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
    }
  }

  @Test
  void refusesAStoreTheReaderRefusesBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.write("receipts/notes.txt", "x");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);

      assertEquals(List.of("AE6008 wrong_files"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void refusesWhenTheSandboxRefusesItsInfoAndWritesNoReceipt() throws IOException {
    receiptFiles.appliedReceipt();

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox.on("GET /v1/info", refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong."));

      assertEquals(List.of("AE6001 unauthorized"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
    }
  }

  @Test
  void failsWithAnIoFailureAndWritesNoReceiptWhenTheSandboxCannotBeReached() throws IOException {
    receiptFiles.appliedReceipt();
    // A mod that was closed leaves its port with nothing listening on it.
    var sandbox = new ScriptedMod();
    sandbox.close();
    siteFiles.servers(sandbox, Sandbox.YES);

    assertThrows(EngineIoException.class, () -> siteFiles.rollBack("r-000000000001"));

    assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
  }

  @Test
  void declinesAReceiptThatIsAlreadyRolledBack() throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Done(2), 3)));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      int requests = sandbox.requests().size();

      // At most one rollback of a receipt is live.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.ALREADY_ROLLED_BACK),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(requests, sandbox.requests().size());
      assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
    }
  }

  @Test
  void declinesAReceiptTheStoreDoesNotHoldBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);

      assertEquals(
          new RollbackOutcome.Declined("r-000000000009", Reason.UNKNOWN_RECEIPT),
          siteFiles.rollBack("r-000000000009"));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
    }
  }

  @Test
  void declinesAReceiptThatIsNotAnAppliedOneBeforeAnyRequest() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    StoredReceipt prepared = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    StoredReceipt rollback = store.complete(prepared, new StoredReceipt.Status.FailedUnanswered());

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);

      // A rollback is never rolled back, whatever its state.
      assertEquals(
          new RollbackOutcome.Declined(rollback.id(), Reason.NOT_AN_APPLY),
          siteFiles.rollBack(rollback.id()));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
    }
  }

  @Test
  void declinesTheReceiptOfALiveApplyOnASandboxBeforeAnyRequest() throws IOException {
    var store = new ReceiptStore(site);
    byte[] review = "not read".getBytes(StandardCharsets.UTF_8);
    StoredReceipt liveDone =
        store.prepareLive(
            new ReceiptStore.ApplyInputs(
                PLAN, "live", List.of(), List.of(), List.of(), Optional.empty()),
            review,
            RollbackReceipts::applied);
    StoredReceipt liveEnded = store.complete(liveDone, done(liveDone, 1728003));
    // A live apply is merged as a sandbox apply is, so reconciliation has nothing left to do.
    StoredReceipt live =
        IndexSites.merge(site, liveEnded, IndexSites.plan(PLAN, store.request(liveEnded), "floor"));
    StoredReceipt failed =
        store.prepareLive(
            new ReceiptStore.ApplyInputs(
                PLAN, "live", List.of(), List.of(), List.of(), Optional.empty()),
            review,
            RollbackReceipts::applied);
    store.complete(failed, new StoredReceipt.Status.FailedUnanswered());

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);

      // Only a live apply writes review.json, so a rollback on the sandbox would mark the live
      // build rolled back and leave it standing. The file is a live apply's whatever it holds.
      assertEquals(
          new RollbackOutcome.Declined(live.id(), Reason.LIVE_APPLY),
          siteFiles.rollBack(live.id()));

      // The decision comes once the server is known, so what the store alone decides comes first.
      assertEquals(
          new RollbackOutcome.Declined(failed.id(), Reason.NOT_DONE),
          siteFiles.rollBack(failed.id()));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
      assertTrue(receiptFiles.receipt(live.id()).contains("\"state\":\"done\""));
    }
  }

  @Test
  void declinesAnApplyThatFailedBeforeAnyRequest() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt failed = store.prepare(PLAN, SERVER, List.of(), RollbackReceipts::applied);
    store.complete(failed, new StoredReceipt.Status.FailedUnanswered());

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);

      assertEquals(
          new RollbackOutcome.Declined(failed.id(), Reason.NOT_DONE),
          siteFiles.rollBack(failed.id()));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
    }
  }
}
