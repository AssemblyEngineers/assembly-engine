package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackLiveReplies.STONE;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.done;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.queued;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.snapshot;
import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReceipts.done;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the stages of a rollback on a live server against a scripted sync mod.
class RollbackLiveStagesTest {
  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  // Writes the receipt of a stage of the plan sent to the server, done and merged, whose request is
  // one cell at the position.
  private void stage(int stage, String server, Position at) throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var store = new ReceiptStore(site);

    StoredReceipt prepared =
        store.prepareStage(
            new ReceiptStore.ApplyInputs(
                PLAN, server, List.of(), List.of(), List.of(), Optional.empty()),
            stage,
            new ReceiptStore.Review(Optional.empty()),
            id ->
                new TransactionRequest(
                    PLAN + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(at, air, stone)))));
    StoredReceipt ended = store.complete(prepared, done(prepared, 1728003));

    IndexSites.merge(site, ended, IndexSites.plan(PLAN, store.request(ended), "stairs"));
  }

  @Test
  void aStageSentToAnotherServerIsNoPartOfTheRun() throws IOException {
    stage(0, "elsewhere", new Position(0, 0, 0));
    stage(1, "sandbox", new Position(1, 0, 0));
    siteFiles.liveRecord();
    String key = keyOf("r-000000000003");

    try (var live = siteFiles.liveMod()) {
      live.on("GET /v1/snapshot", snapshot(STONE, STONE));
      live.on("POST /v1/transactions", queued(key, 1));
      live.on(lookupRoute(key), done(key, 1));

      RollbackOutcome outcome =
          new Rollbacker(site).rollBackStages("r-000000000002", "servers.json", "sandbox", _ -> {});

      // The server's one stage went back, and the stage sent to another server is neither read
      // nor written nor refused: it is that server's.
      var finished = assertInstanceOf(RollbackOutcome.StagesRolledBack.class, outcome);
      assertEquals(1, finished.rolledBack().size());
      assertEquals(List.of(), finished.findings());
      assertEquals(4, live.requests().size());
    }

    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
  }

  @Test
  void aStageNamedOnAnotherServerIsRefusedBeforeAnyRequest() throws IOException {
    stage(0, "elsewhere", new Position(0, 0, 0));
    stage(1, "sandbox", new Position(1, 0, 0));
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      RollbackOutcome outcome =
          new Rollbacker(site).rollBackStages("r-000000000001", "servers.json", "sandbox", _ -> {});

      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", RollbackOutcome.Reason.OTHER_SERVER),
          outcome);
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void rollsBackThePlanOnTheLiveServerThatASandboxRehearsedFirst() throws IOException {
    stage(0, "elsewhere", new Position(0, 0, 0));
    stage(1, "elsewhere", new Position(1, 0, 0));
    stage(0, "sandbox", new Position(0, 0, 0));
    stage(1, "sandbox", new Position(1, 0, 0));
    siteFiles.liveRecord();
    String last = keyOf("r-000000000005");
    String first = keyOf("r-000000000006");

    try (var live = siteFiles.liveMod()) {
      live.on("GET /v1/snapshot", snapshot(STONE, STONE));
      live.on("POST /v1/transactions", queued(last, 1), queued(first, 1));
      live.on(lookupRoute(last), done(last, 1));
      live.on(lookupRoute(first), done(first, 1));

      RollbackOutcome outcome =
          new Rollbacker(site).rollBackStages("r-000000000004", "servers.json", "sandbox", _ -> {});

      // Both of the live server's stages go back, last first, though the rehearsal holds a done
      // receipt of each stage too.
      var finished = assertInstanceOf(RollbackOutcome.StagesRolledBack.class, outcome);
      assertEquals(List.of(), finished.findings());
      assertEquals(
          List.of("r-000000000003", "r-000000000004"),
          finished.rolledBack().stream()
              .map(RollbackOutcome.StageRolledBack::rolledBack)
              .sorted()
              .toList());
    }

    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
    assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"done\"}"));
    assertTrue(receiptFiles.receipt("r-000000000003").endsWith("\"state\":\"rolled_back\"}"));
    assertTrue(receiptFiles.receipt("r-000000000004").endsWith("\"state\":\"rolled_back\"}"));
  }
}
