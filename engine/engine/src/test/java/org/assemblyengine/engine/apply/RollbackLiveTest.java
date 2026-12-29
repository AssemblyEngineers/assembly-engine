package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackLiveReplies.AIR;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.COBBLESTONE;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.PLANKS;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.STONE;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.chunk;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.done;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.failed;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.queued;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.snapshot;
import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins a rollback on a live server against a scripted sync mod: the gate, the reads, the cells it
/// leaves, the receipts it writes and what ends it.
class RollbackLiveTest {
  private static final String RENDER = ".ae/plans/" + PLAN + "/renders/top.before.png";
  private static final String RECORD = ".ae/reviews/" + PLAN + ".rollback.json";
  private static final String SNAPSHOT = "GET /v1/snapshot";
  private static final String INFO = "GET /v1/info";
  private static final String POST = "POST /v1/transactions";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String THIRD = "r-000000000003";

  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  @Test
  void aProvenInverseSendsRunningWaterOutsideTheMarkedPathButLeavesAChangedUnit()
      throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var applied =
        receiptFiles.appliedReceipt(
            id ->
                new TransactionRequest(
                    keyOf(id),
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(
                        List.of(
                            new Cell(new Position(0, 0, 0), stone, air),
                            new Cell(new Position(1, 0, 0), stone, air)),
                        List.of(new Cell(new Position(2, 0, 0), stone, air)))),
            "floor");
    siteFiles.liveRecord();
    String flowing = "{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"12\"}}";
    String source = "{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"0\"}}";
    try (var live = siteFiles.liveMod(Info.PROTOCOL)) {
      live.on(SNAPSHOT, snapshot(flowing, source, flowing));
      live.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.reply(
              200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));
      live.on(POST, queued(keyOf(SECOND), 1));
      live.on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), 1));
      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));
      assertEquals(
          List.of(new LeftCell(0, 0, 0, LeftCause.UNIT), new LeftCell(1, 0, 0, LeftCause.CHANGED)),
          outcome.left());
      assertEquals(
          List.of(
              List.of(
                  new Cell(
                      new Position(2, 0, 0),
                      air,
                      stone,
                      Optional.of(TransactionState.idOf(keyOf(FIRST)))))),
          sent(live).units());
      assertInstanceOf(
          org.assemblyengine.engine.reader.Reading.Accepted.class, new ReceiptStore(site).read());
    }
  }

  @Test
  void runningWaterIsReadOnceAndOnlyTheUnchangedUnitIsSent() throws IOException {
    var store = new ReceiptStore(site);
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, "sandbox", List.of(), List.of(), List.of(), Optional.empty(), at -> at.x() != 1);
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var applied =
        store.prepare(
            inputs,
            id ->
                new TransactionRequest(
                    keyOf(id),
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(
                        List.of(
                            new Cell(new Position(0, 0, 0), stone, air),
                            new Cell(new Position(1, 0, 0), stone, air)),
                        List.of(new Cell(new Position(2, 0, 0), stone, air)))));
    var completed = store.complete(applied, RollbackReceipts.done(applied, 1728003));
    IndexSites.merge(site, completed, IndexSites.plan(PLAN, store.request(completed), "floor"));
    siteFiles.liveRecord();
    String running = "{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"12\"}}";
    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(running, running, running));
      live.on(POST, queued(keyOf(SECOND), 1));
      live.on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), 1));
      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));
      assertEquals(
          List.of(new LeftCell(0, 0, 0, LeftCause.UNIT), new LeftCell(1, 0, 0, LeftCause.CHANGED)),
          outcome.left());
      assertEquals(
          List.of(SNAPSHOT, INFO, POST, lookupRoute(keyOf(SECOND))),
          live.requests().stream().map(RollbackLiveTest::route).toList());
      var request =
          assertInstanceOf(
              Parsed.Accepted.class, TransactionRequest.read(live.posted().getFirst()));
      var sent = assertInstanceOf(TransactionRequest.class, request.value());
      assertEquals(
          List.of(
              List.of(
                  new Cell(
                      new Position(2, 0, 0),
                      new Content.Plain("minecraft:water", Map.of("level", "12")),
                      stone))),
          sent.units());
      assertInstanceOf(org.assemblyengine.engine.reader.Reading.Accepted.class, store.read());
    }
  }

  @Test
  void leavesTheUnitOfAChangedCellAndWritesBackTheOther() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    String key = keyOf(SECOND);

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, PLANKS, STONE));
      live.on(POST, queued(key, 1));
      live.on(lookupRoute(key), done(key, 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(new LeftCell(0, 0, 0, LeftCause.UNIT), new LeftCell(1, 0, 0, LeftCause.CHANGED)),
          outcome.left());
      assertEquals(1, outcome.cells());
      assertEquals(
          List.of(SNAPSHOT, INFO, POST, lookupRoute(key)),
          live.requests().stream().map(RollbackLiveTest::route).toList());
    }

    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"rolled_back\""));
    assertEquals(
        Files.readString(site.resolve(RECORD), StandardCharsets.UTF_8),
        Files.readString(
            site.resolve("receipts/" + SECOND + "/review.json"), StandardCharsets.UTF_8));
  }

  // A request as the mod's list holds it, without its query or its key.
  private static String route(String request) {
    int query = request.indexOf('?');
    return request.substring(0, query >= 0 ? query : request.indexOf(" Bearer"));
  }

  @Test
  void sendsNoTransactionWhenEveryCellStays() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(PLANKS, PLANKS, PLANKS));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(0, outcome.cells());
      assertEquals(3, outcome.left().size());
      assertEquals(
          List.of(SNAPSHOT), live.requests().stream().map(RollbackLiveTest::route).toList());
    }

    assertTrue(Files.notExists(site.resolve("receipts/" + SECOND + "/request.json")));
    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"rolled_back\""));
  }

  @Test
  void goesOnWithoutTheCellsBesideABlockTheModSaysWouldLoseItsSupport() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    String first = keyOf(SECOND);
    String second = keyOf(THIRD);
    var torch = new Position(2, 1, 0);

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, COBBLESTONE, STONE));
      live.on(POST, queued(first, 3), queued(second, 2));
      live.on(lookupRoute(first), failed(first, 3, FailureCode.SUPPORT_REMOVED, torch));
      live.on(lookupRoute(second), done(second, 2));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(THIRD, outcome.receiptId());
      assertEquals(List.of(new LeftCell(2, 0, 0, LeftCause.SUPPORT)), outcome.left());
    }

    assertTrue(receiptFiles.receipt(SECOND).contains("\"state\":\"failed\""));
    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"rolled_back\""));
  }

  @Test
  void aSupportFailureBesideACellOfATwoCellUnitLeavesTheWholeUnit() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    String first = keyOf(SECOND);
    String second = keyOf(THIRD);

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, COBBLESTONE, STONE));
      live.on(POST, queued(first, 3), queued(second, 1));
      live.on(
          lookupRoute(first), failed(first, 3, FailureCode.SUPPORT_REMOVED, new Position(0, 1, 0)));
      live.on(lookupRoute(second), done(second, 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(new LeftCell(0, 0, 0, LeftCause.SUPPORT), new LeftCell(1, 0, 0, LeftCause.UNIT)),
          outcome.left());
    }
  }

  @Test
  void endsWithTheFindingOfASupportFailureBesideNoCellItSent() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    String key = keyOf(SECOND);

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, COBBLESTONE, STONE));
      live.on(POST, queued(key, 3));
      live.on(lookupRoute(key), failed(key, 3, FailureCode.SUPPORT_REMOVED, new Position(9, 9, 9)));

      assertEquals(List.of("AE6007 support_removed"), refusal(siteFiles.rollBack(FIRST)));
    }

    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"done\""));
  }

  @Test
  void endsWithTheFindingOfAnyOtherFailureAndKeepsTheReceiptDone() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    String key = keyOf(SECOND);

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, COBBLESTONE, STONE));
      live.on(POST, queued(key, 3));
      live.on(
          lookupRoute(key), failed(key, 3, FailureCode.EXPECTATION_FAILED, new Position(0, 0, 0)));

      assertEquals(List.of("AE6007 expectation_failed"), refusal(siteFiles.rollBack(FIRST)));
    }

    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"done\""));
  }

  @Test
  void aChunkThatIsNotOkIsRefusedAndNeverReadAsAir() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, new Reply(200, chunk("\"status\":\"unsafe\"")));

      assertEquals(List.of("AE6009 unknown_content"), refusal(siteFiles.rollBack(FIRST)));

      assertTrue(live.requests().stream().noneMatch(request -> request.startsWith(POST)));
    }

    assertEquals(List.of(FIRST), receiptFiles.receipts());
  }

  @Test
  void aPropertyTheMasksNameIsNoChange() throws IOException {
    String fence = "minecraft:oak_fence";
    var air = new Content.Plain("minecraft:air", Map.of());
    var line = new Content.Plain(fence, Map.of("north", "false"));
    receiptFiles.appliedReceipt(
        id ->
            new TransactionRequest(
                PLAN + ":" + id,
                "minecraft:overworld",
                1728600,
                Map.of(fence, new Mask(List.of("north"), List.of(), List.of())),
                List.of(List.of(new Cell(new Position(0, 0, 0), air, line)))),
        "fence");
    siteFiles.liveRecord();
    String key = keyOf(SECOND);
    // The game settled `north` since the apply, which is no one's change.
    String settled = "{\"block\":\"" + fence + "\",\"properties\":{\"north\":\"true\"}}";

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(settled, AIR, AIR));
      live.on(POST, queued(key, 1));
      live.on(lookupRoute(key), done(key, 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(List.of(), outcome.left());
      assertEquals(1, outcome.cells());
    }
  }

  @Test
  void aPostTheGameSettledIsNoChangeSinceTheRollbackJudgesCellsUnderItsOwnMasks()
      throws IOException {
    String wall = "minecraft:cobblestone_wall";
    var air = new Content.Plain("minecraft:air", Map.of());
    var written =
        new Content.Plain(
            wall,
            Map.of("east", "low", "north", "none", "south", "none", "up", "false", "west", "low"));
    // The apply masked the sides and left the post out, as the vanilla pack does.
    var sides = new Mask(List.of("east", "north", "south", "west"), List.of(), List.of());
    siteFiles.lockWalls();
    receiptFiles.appliedReceipt(
        id ->
            new TransactionRequest(
                PLAN + ":" + id,
                "minecraft:overworld",
                1728600,
                Map.of(wall, sides),
                List.of(List.of(new Cell(new Position(0, 0, 0), air, written)))),
        "wall");
    siteFiles.liveRecord();
    String key = keyOf(SECOND);
    // The game settled `up` since the apply, which is no one's change.
    String settled =
        "{\"block\":\""
            + wall
            + "\",\"properties\":{\"east\":\"low\",\"north\":\"none\",\"south\":\"none\","
            + "\"up\":\"true\",\"west\":\"low\"}}";

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(settled));
      live.on(POST, queued(key, 1));
      live.on(lookupRoute(key), done(key, 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(List.of(), outcome.left());
      assertEquals(1, outcome.cells());
    }
  }

  @Test
  void takesTheExpiryFromTheInfoAfterTheReads() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    String key = keyOf(SECOND);

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, COBBLESTONE, STONE));
      // The server's clock runs on while the cells are read.
      live.before(SNAPSHOT, () -> live.on(INFO, info(1729000)));
      live.on(POST, queued(key, 3));
      live.on(lookupRoute(key), done(key, 3));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(1729600, sent(live).notAfterTick());
    }
  }

  // The one transaction the live server was sent.
  private static TransactionRequest sent(ScriptedMod live) {
    assertEquals(1, live.posted().size());

    return switch (TransactionRequest.read(live.posted().getFirst())) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
      case Parsed<TransactionRequest> other -> throw new AssertionError(other.toString());
    };
  }

  @Test
  void refusesAReceiptSentToAnotherServerBeforeTheGate() throws IOException {
    receiptFiles.appliedReceipt();

    try (var live = new ScriptedMod()) {
      siteFiles.write(
          "servers.json",
          """
          {
            "other": {"key": "other-key", "port": %d, "sandbox": false, "sites": ["{site}"]}
          }
          """
              .formatted(live.port()));

      assertEquals(
          new RollbackOutcome.Declined(FIRST, RollbackOutcome.Reason.OTHER_SERVER),
          new Rollbacker(site).rollBack(FIRST, "servers.json", "other"));

      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void anIndexOnlyReceiptOnALiveServerPassesTheGateAndSendsNothing() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                PLAN, RollbackReceipts.SERVER, "minecraft:overworld", List.of(), List.of()),
            new ReceiptStore.Review(Optional.empty()));
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    IndexSites.merge(site, done, IndexSites.unowned(PLAN, RollbackReceipts.applied(FIRST)));
    siteFiles.liveRecord();

    try (var live = new ScriptedMod()) {
      siteFiles.servers(live, Sandbox.NO);

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(0, outcome.cells());
      assertEquals(List.of(), outcome.left());
      assertEquals(List.of(), live.requests());
    }

    assertTrue(Files.exists(site.resolve("receipts/" + SECOND + "/review.json")));
  }

  @Test
  void aRecordOfTheApplyDoesNotPassTheGateOfTheRollback() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    Files.move(site.resolve(RECORD), site.resolve(".ae/reviews/" + PLAN + ".json"));

    try (var live = siteFiles.liveMod()) {
      assertEquals(List.of("AE6016 no_record"), refusal(siteFiles.rollBack(FIRST)));

      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void aRenderThatChangedRefusesTheRollbackAtTheRender() throws IOException {
    receiptFiles.appliedReceipt();
    siteFiles.liveRecord();
    siteFiles.write(RENDER, "another render\n");

    try (var live = siteFiles.liveMod()) {
      assertEquals(List.of("AE6016 render_changed"), refusal(siteFiles.rollBack(FIRST)));

      assertEquals(List.of(), live.requests());
    }
  }
}
