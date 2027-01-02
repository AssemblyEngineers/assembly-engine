package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.SharedRollbackFixture;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Check shared inverses from a sibling assembly using the recorded apply and current protections.
class SharedRollbackTest {
  @TempDir Path root;
  private SharedRollbackFixture fixture;
  private Rollbacker rollback;
  private ReceiptStore store;

  @BeforeEach
  void setup() throws IOException {
    fixture = new SharedRollbackFixture(root);
    var sibling = OpenedWorld.readAssembly(root, "blue");
    rollback = new Rollbacker(sibling);
    store = new ReceiptStore(sibling);
  }

  @Test
  void reversesOnlyTheRecordedClaimWithoutAPlanDesignOrServer() throws IOException {
    var target = fixture.offline();
    Files.move(
        root.resolve(PlanPaths.directory(fixture.world(), target.planId())),
        root.resolve("removed-plan"));
    Files.delete(root.resolve("amber/dabs.ae"));
    Files.delete(root.resolve("amber/assembly.ae"));
    var result =
        assertInstanceOf(
            RollbackOutcome.RolledBack.class,
            rollback.sharedRollback(target.id(), "absent.json", "other", FileDurability.SYSTEM));
    assertEquals(0, result.cells());
    var history = history();
    assertInstanceOf(StoredReceipt.Status.RolledBack.class, history.getFirst().status());
    var inverse = history.getLast();
    assertEquals(result.receiptId(), inverse.id());
    assertEquals(target.planId(), inverse.planId());
    assertEquals(target.server(), inverse.server());
    assertEquals("amber", inverse.claimEntry().orElseThrow().assembly());
    assertTrue(inverse.indexOnly());
    var repeated = assertInstanceOf(RollbackOutcome.Declined.class, reverse(target));
    assertEquals(RollbackOutcome.Reason.ALREADY_ROLLED_BACK, repeated.reason());
    assertEquals(history, history());
  }

  @Test
  void refusesForeignProtectionBeforeSandboxReceiptAllocation() throws IOException {
    var target = fixture.sent();
    fixture.protect();
    Files.delete(root.resolve("blue/assembly.ae"));
    rollback = new Rollbacker(OpenedWorld.readAssembly(root, "amber"));
    try (var mod = new ScriptedMod()) {
      configure(mod, Role.SANDBOX);
      var refused = assertThrows(Refusal.class, () -> reverse(target));
      assertTrue(refused.reason().contains("Assembly amber cannot write"));
      assertTrue(refused.reason().contains("protected by assembly blue"));
      assertEquals(List.of(target), history());
      assertTrue(mod.posted().isEmpty());
    }
  }

  @Test
  void rollsBackAfterTheOriginalShareIsDropped() throws IOException {
    var target = fixture.sent();
    fixture.dropOriginalShare();
    try (var mod = new ScriptedMod()) {
      configure(mod, Role.SANDBOX);
      var result = assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(target));
      assertEquals(1, result.cells());
      assertEquals(1, mod.posted().size());
    }
  }

  @Test
  void leavesTheProtectedDriftAndSendsOnlyTheUnprotectedCell() throws IOException {
    var target = fixture.sentPair();
    fixture.protect();
    try (var mod = new ScriptedMod()) {
      live(mod, target);
      mod.on(
          "GET /v1/snapshot",
          RollbackLiveReplies.world(Map.of(new Position(2, 1, 1), RollbackLiveReplies.STONE)));
      var result = assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(target));
      assertEquals(1, result.cells());
      assertEquals(1, result.left().size());
      assertEquals(1, mod.posted().size());
    }
  }

  @Test
  void recordsAnUnsentInverseWhenAllProtectedCellsDrifted() throws IOException {
    var target = fixture.sent();
    fixture.protect();
    try (var mod = new ScriptedMod()) {
      live(mod, target);
      mod.on("GET /v1/snapshot", RollbackLiveReplies.world(Map.of()));
      var result = assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(target));
      assertEquals(0, result.cells());
      assertEquals(1, result.left().size());
      assertTrue(mod.posted().isEmpty());
      assertTrue(history().getLast().indexOnly());
    }
  }

  @Test
  void refusesProtectedCellsStillSelectedForALiveInverse() throws IOException {
    var target = fixture.sent();
    fixture.protect();
    try (var mod = new ScriptedMod()) {
      live(mod, target);
      mod.on(
          "GET /v1/snapshot",
          RollbackLiveReplies.world(Map.of(new Position(1, 1, 1), RollbackLiveReplies.STONE)));
      assertThrows(Refusal.class, () -> reverse(target));
      assertTrue(mod.posted().isEmpty());
      assertEquals(List.of(target), history());
    }
  }

  private void live(ScriptedMod mod, StoredReceipt target) throws IOException {
    configure(mod, Role.LIVE);
    var image = PlanPaths.directory(fixture.world(), target.planId()) + "/renders/top.before.png";
    Files.createDirectories(root.resolve(image).getParent());
    var bytes = new byte[] {1};
    Files.write(root.resolve(image), bytes);
    var hash = Fingerprint.of(bytes).text();
    var review =
        new InspectionRecord(
            "reader", target.planId(), hash, List.of(new InspectionRecord.Render(image, hash)));
    var path =
        root.resolve(InspectionRecord.path(fixture.world(), target.planId(), ".rollback.json"));
    Files.createDirectories(path.getParent());
    Files.write(path, review.toBytes());
  }

  @Test
  void refusesAnUnrelatedServerAndDamagedEvidenceBeforeLookup() throws IOException {
    var target = fixture.sent();
    var result =
        rollback.sharedRollback(target.id(), "absent.json", "other", FileDurability.SYSTEM);
    var declined = assertInstanceOf(RollbackOutcome.Declined.class, result);
    assertEquals(target.id(), declined.receiptId());
    assertEquals(RollbackOutcome.Reason.OTHER_SERVER, declined.reason());
    assertEquals(List.of(target), history());
    Files.delete(root.resolve(store.directory()).resolve(target.id()).resolve("claims.json"));
    var refused = assertThrows(Refusal.class, () -> reverse(target));
    assertTrue(refused.getMessage().contains("AE4407"));
    try (var entries = Files.list(root.resolve(store.directory()))) {
      assertEquals(1, entries.filter(Files::isDirectory).count());
    }
  }

  @Test
  void holdsTheWorldLockThroughSubmissionAndPublishesTheRecordedInverse() throws IOException {
    var target = fixture.sent();
    try (var mod = new ScriptedMod()) {
      configure(mod, Role.SANDBOX);
      mod.before(
          "POST /v1/transactions",
          () ->
              assertThrows(
                  EngineIoException.class,
                  () -> IndexFiles.sharedLock(fixture.world(), FileDurability.SYSTEM)));
      var result = assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(target));
      assertEquals(1, result.cells());
      var history = history();
      assertInstanceOf(StoredReceipt.Status.RolledBack.class, history.getFirst().status());
      var inverse = history.getLast();
      assertEquals(
          target.claimEntry().orElseThrow().assembly(),
          inverse.claimEntry().orElseThrow().assembly());
      assertTrue(inverse.indexAfter().isPresent());
      assertEquals(2, mod.requests().size());
    }
  }

  /// Both targets use the same recorded server name.
  private enum Role {
    SANDBOX,
    LIVE
  }

  private void configure(ScriptedMod mod, Role role) throws IOException {
    Files.writeString(
        root.resolve("servers.json"),
        """
        {"sandbox":{"port":%d,"key":"test","sandbox":%b,"sites":["%s"]}}
        """
            .formatted(mod.port(), role == Role.SANDBOX, root));
    var target = history().getFirst();
    var done =
        new TransactionState(
            target.planId() + ":" + ReceiptStore.idOf(2),
            new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED),
            1,
            1,
            new Progress.Done(4));
    mod.on("GET /v1/info", RollbackReplies.info(10))
        .on("POST /v1/transactions", RollbackReplies.reply(202, done));
  }

  private RollbackOutcome reverse(StoredReceipt target) throws IOException {
    return rollback.sharedRollback(
        target.id(), "servers.json", target.server(), FileDurability.SYSTEM);
  }

  private List<StoredReceipt> history() throws IOException {
    return ((Outcome.Done<List<StoredReceipt>>) store.checked()).value();
  }
}
