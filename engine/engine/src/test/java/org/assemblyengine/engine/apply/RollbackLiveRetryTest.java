package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackLiveReplies.AIR;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.PLANKS;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.STONE;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.done;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.failed;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.queued;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.snapshot;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.world;
import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the cells a live rollback leaves, in what order it lists them, and how its attempts follow
/// one another and end, against a scripted sync mod.
class RollbackLiveRetryTest {
  private static final String SNAPSHOT = "GET /v1/snapshot";
  private static final String INFO = "GET /v1/info";
  private static final String POST = "POST /v1/transactions";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String THIRD = "r-000000000003";
  private static final String FOURTH = "r-000000000004";

  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  // The request of an apply with a unit of one cell at each position, each expecting air and
  // writing stone.
  private static ReceiptStore.RequestBuilder oneCellUnits(Position... at) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());

    return id ->
        new TransactionRequest(
            PLAN + ":" + id,
            "minecraft:overworld",
            1728600,
            Map.of(),
            Arrays.stream(at).map(cell -> List.of(new Cell(cell, air, stone))).toList());
  }

  // The requests a live mod received, without their queries or their keys.
  private static List<String> routes(ScriptedMod live) {
    return live.requests().stream()
        .map(request ->
            request.substring(
                0, request.indexOf('?') >= 0 ? request.indexOf('?') : request.indexOf(" Bearer")))
        .toList();
  }

  // The nth transaction the live server was sent.
  private static TransactionRequest sent(ScriptedMod live, int n) {
    return switch (TransactionRequest.read(live.posted().get(n))) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
      case Parsed<TransactionRequest> other -> throw new AssertionError(other.toString());
    };
  }

  @Test
  void aSandboxUsesTheExactInverseAtTheByteLimitAndRefusesAnOversizedExactBody()
      throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var at = new Position(0, 0, 0);
    var applied =
        receiptFiles.appliedReceipt(
            id ->
                new TransactionRequest(
                    keyOf(id),
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(at, stone, air)))),
            "row");
    var exact =
        new TransactionRequest(
            keyOf(SECOND),
            "minecraft:overworld",
            601,
            Map.of(),
            List.of(List.of(new Cell(at, air, stone))));
    var verified =
        new TransactionRequest(
            keyOf(SECOND),
            "minecraft:overworld",
            601,
            Map.of(),
            List.of(
                List.of(
                    new Cell(at, air, stone, Optional.of(TransactionState.idOf(keyOf(FIRST)))))));
    int limit = exact.toBytes().length;
    assertEquals(89, verified.toBytes().length - limit);
    var warnings = new ArrayList<Finding>();
    try (var sandbox = siteFiles.doneSandbox(SECOND, 1, Info.PROTOCOL)) {
      sandbox.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.reply(
              200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));
      var tooLarge = new Rollbacker(site, warnings::addAll, limit - 1);
      assertEquals(
          List.of("AE6006 body_too_large"),
          refusal(tooLarge.rollBack(FIRST, "servers.json", "sandbox")));
      assertEquals(List.of(FIRST), receiptFiles.receipts());
      assertEquals(0, sandbox.posted().size());
      var bounded = new Rollbacker(site, warnings::addAll, limit);
      assertInstanceOf(
          RollbackOutcome.RolledBack.class, bounded.rollBack(FIRST, "servers.json", "sandbox"));
      assertEquals(List.of(FIRST, SECOND), receiptFiles.receipts());
      assertEquals(1, sandbox.posted().size());
      assertEquals(exact, sent(sandbox, 0));
      assertEquals("too_large", warnings.getLast().cause().text());
    }
  }

  @Test
  void aSourceElsewhereExplainsAnUnmarkedAirFailureOnAnOlderMod() throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var source = new Content.Plain("minecraft:water", Map.of("level", "0"));
    var at = new Position(0, 0, 0);
    receiptFiles.appliedReceipt(
        id ->
            new TransactionRequest(
                keyOf(id),
                "minecraft:overworld",
                1728600,
                Map.of(),
                List.of(
                    List.of(new Cell(at, stone, air)),
                    List.of(new Cell(new Position(1, 0, 0), stone, source)))),
        "row");
    try (var sandbox = siteFiles.doneSandbox(SECOND, 2, Info.PROTOCOL_WITHOUT_RUNNING_WATER)) {
      sandbox.on(POST, queued(keyOf(SECOND), 2));
      sandbox.on(
          lookupRoute(keyOf(SECOND)), failed(keyOf(SECOND), 2, FailureCode.EXPECTATION_FAILED, at));
      assertEquals(
          List.of("AE6007 expectation_failed", "AE6020 too_old"),
          refusal(siteFiles.rollBack(FIRST)));
      assertEquals(1, sandbox.posted().size());
      assertEquals(source, sent(sandbox, 0).units().getFirst().getFirst().expect());
    }
  }

  @Test
  void anOversizedInverseFallsBackBeforePreparingAndReselectsWholeUnits() throws IOException {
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
                        List.of(new Cell(new Position(0, 0, 0), stone, air)),
                        List.of(new Cell(new Position(1, 0, 0), stone, air)))),
            "row");
    siteFiles.liveRecord();
    var warnings = new ArrayList<Finding>();
    try (var live = siteFiles.liveMod(Info.PROTOCOL)) {
      live.on(
          SNAPSHOT,
          snapshot("{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"1\"}}", AIR));
      live.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.reply(
              200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));
      live.on(POST, queued(keyOf(SECOND), 1));
      live.on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), 1));
      var rollback = new Rollbacker(site, warnings::addAll, 300);
      var result =
          assertInstanceOf(
              RollbackOutcome.RolledBack.class,
              rollback.rollBack(FIRST, "servers.json", "sandbox"));
      assertEquals(List.of(new LeftCell(0, 0, 0, LeftCause.CHANGED)), result.left());
      assertEquals(List.of(FIRST, SECOND), receiptFiles.receipts());
      assertEquals(List.of(1), cellsOfEachTransaction(live));
      assertEquals(
          List.of(List.of(new Cell(new Position(1, 0, 0), air, stone))), sent(live, 0).units());
      assertEquals(1, warnings.size());
      assertEquals("AE6021", warnings.getFirst().code().text());
      assertEquals("too_large", warnings.getFirst().cause().text());
    }
  }

  @Test
  void aLegacyRetryCountsTheFloodedCellAndTheNewSupportOmission() throws IOException {
    retryAfterFlooding(Info.PROTOCOL_WITHOUT_RUNNING_WATER);
  }

  @Test
  void anOversizedRetryCountsTheFloodedCellAndTheNewSupportOmission() throws IOException {
    retryAfterFlooding(Info.PROTOCOL);
  }

  /// The limit fits exactly B and C. A is flooded, then support beside B prevents its rollback. The
  /// verified inverse still exceeds the limit with just A and C on the second attempt.
  private void retryAfterFlooding(String protocol) throws IOException {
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
                        List.of(new Cell(new Position(0, 0, 0), stone, air)),
                        List.of(new Cell(new Position(3, 0, 0), air, stone)),
                        List.of(new Cell(new Position(6, 0, 0), air, stone)))),
            "row");
    siteFiles.liveRecord();
    String flowing = "{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"1\"}}";
    var exact =
        new TransactionRequest(
            keyOf(SECOND),
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(
                List.of(new Cell(new Position(6, 0, 0), stone, air)),
                List.of(new Cell(new Position(3, 0, 0), stone, air))));
    var warnings = new ArrayList<Finding>();
    try (var live = siteFiles.liveMod(protocol)) {
      live.on(SNAPSHOT, snapshot(flowing, AIR, AIR, STONE, AIR, AIR, STONE));
      live.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.reply(
              200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));
      live.on(POST, queued(keyOf(SECOND), 2), queued(keyOf(THIRD), 1));
      live.on(
          lookupRoute(keyOf(SECOND)),
          failed(keyOf(SECOND), 2, FailureCode.SUPPORT_REMOVED, new Position(3, 1, 0)));
      live.on(lookupRoute(keyOf(THIRD)), done(keyOf(THIRD), 1));
      var rollback = new Rollbacker(site, warnings::addAll, exact.toBytes().length);
      var result =
          assertInstanceOf(
              RollbackOutcome.RolledBack.class,
              rollback.rollBack(FIRST, "servers.json", "sandbox"));
      assertEquals(
          List.of(
              new LeftCell(0, 0, 0, LeftCause.CHANGED), new LeftCell(3, 0, 0, LeftCause.SUPPORT)),
          result.left());
      assertEquals(List.of(2, 1), cellsOfEachTransaction(live));
      assertEquals(exact, sent(live, 0));
      assertEquals(List.of(FIRST, SECOND, THIRD), receiptFiles.receipts());
      assertEquals(
          protocol.equals(Info.PROTOCOL) ? List.of("too_large", "too_large") : List.of(),
          warnings.stream().map(finding -> finding.cause().text()).toList());
      assertEquals(
          List.of(List.of(new Cell(new Position(6, 0, 0), stone, air))), sent(live, 1).units());
    }
  }

  @Test
  void aThirdAttemptKeepsEveryCellTheFailuresBeforeItLeft() throws IOException {
    var first = new Position(0, 0, 0);
    var second = new Position(3, 0, 0);
    receiptFiles.appliedReceipt(
        oneCellUnits(first, second, new Position(6, 0, 0), new Position(9, 0, 0)), "row");
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, AIR, AIR, STONE, AIR, AIR, STONE, AIR, AIR, STONE));
      live.on(POST, queued(keyOf(SECOND), 4), queued(keyOf(THIRD), 3), queued(keyOf(FOURTH), 2));
      live.on(
          lookupRoute(keyOf(SECOND)),
          failed(keyOf(SECOND), 4, FailureCode.SUPPORT_REMOVED, new Position(0, 1, 0)));
      live.on(
          lookupRoute(keyOf(THIRD)),
          failed(keyOf(THIRD), 3, FailureCode.SUPPORT_REMOVED, new Position(3, 1, 0)));
      live.on(lookupRoute(keyOf(FOURTH)), done(keyOf(FOURTH), 2));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      // The second failure names a place beside the second cell alone, and the third attempt still
      // leaves the first cell the first failure named.
      assertEquals(FOURTH, outcome.receiptId());
      assertEquals(2, outcome.cells());
      assertEquals(
          List.of(
              new LeftCell(0, 0, 0, LeftCause.SUPPORT), new LeftCell(3, 0, 0, LeftCause.SUPPORT)),
          outcome.left());
      assertEquals(List.of(4, 3, 2), cellsOfEachTransaction(live));
      assertEquals(
          List.of(
              SNAPSHOT,
              INFO,
              POST,
              lookupRoute(keyOf(SECOND)),
              SNAPSHOT,
              INFO,
              POST,
              lookupRoute(keyOf(THIRD)),
              SNAPSHOT,
              INFO,
              POST,
              lookupRoute(keyOf(FOURTH))),
          routes(live));
    }

    assertEquals(List.of(FIRST, SECOND, THIRD, FOURTH), receiptFiles.receipts());
    assertTrue(receiptFiles.receipt(SECOND).contains("\"state\":\"failed\""));
    assertTrue(receiptFiles.receipt(THIRD).contains("\"state\":\"failed\""));
    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"rolled_back\""));
  }

  // How many cells each transaction the live server was sent holds.
  private static List<Integer> cellsOfEachTransaction(ScriptedMod live) {
    return IntStream.range(0, live.posted().size())
        .mapToObj(n -> sent(live, n).units().stream().mapToInt(List::size).sum())
        .toList();
  }

  @Test
  void aPlaceBesideOnlyACellThatStayedEndsTheRunWithTheFailure() throws IOException {
    receiptFiles.appliedReceipt(oneCellUnits(new Position(0, 0, 0), new Position(4, 0, 0)), "row");
    siteFiles.liveRecord();
    String key = keyOf(SECOND);

    try (var live = siteFiles.liveMod()) {
      // The first cell is changed, so it stays, and the failure names a place above it alone.
      live.on(SNAPSHOT, snapshot(PLANKS, AIR, AIR, AIR, STONE));
      live.on(POST, queued(key, 1));
      live.on(lookupRoute(key), failed(key, 1, FailureCode.SUPPORT_REMOVED, new Position(0, 1, 0)));

      assertEquals(List.of("AE6007 support_removed"), refusal(siteFiles.rollBack(FIRST)));

      // The run reads the cells and sends nothing more after the failure.
      assertEquals(List.of(SNAPSHOT, INFO, POST, lookupRoute(key)), routes(live));
    }

    assertEquals(List.of(FIRST, SECOND), receiptFiles.receipts());
    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"done\""));
  }

  @Test
  void aRetryThatWouldLeaveNoMoreCellsThanTheFailureBeforeItEndsTheRunAndARerunGoesOn()
      throws IOException {
    receiptFiles.appliedReceipt(
        oneCellUnits(new Position(0, 0, 0), new Position(3, 0, 0), new Position(6, 0, 0)), "row");
    siteFiles.liveRecord();
    String failedKey = keyOf(SECOND);
    String rerunKey = keyOf(THIRD);

    try (var live = siteFiles.liveMod()) {
      // Players have changed the first two cells at the first read, so the request holds the third,
      // which fails for a place above it. They put the first two back before the second read, which
      // so leaves one cell, against the two the failed attempt left.
      live.on(
          SNAPSHOT,
          snapshot(PLANKS, AIR, AIR, PLANKS, AIR, AIR, STONE),
          snapshot(STONE, AIR, AIR, STONE, AIR, AIR, STONE));
      live.on(POST, queued(failedKey, 1), queued(rerunKey, 3));
      live.on(
          lookupRoute(failedKey),
          failed(failedKey, 1, FailureCode.SUPPORT_REMOVED, new Position(6, 1, 0)));
      live.on(lookupRoute(rerunKey), done(rerunKey, 3));

      assertEquals(List.of("AE6007 support_removed"), refusal(siteFiles.rollBack(FIRST)));

      // The run reads once more and sends nothing after the failure.
      assertEquals(List.of(SNAPSHOT, INFO, POST, lookupRoute(failedKey), SNAPSHOT), routes(live));
      assertEquals(List.of(FIRST, SECOND), receiptFiles.receipts());
      assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"done\""));

      // The next command reads the world afresh and sends every cell.
      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(THIRD, outcome.receiptId());
      assertEquals(3, outcome.cells());
      assertEquals(List.of(), outcome.left());
    }

    assertTrue(receiptFiles.receipt(FIRST).contains("\"state\":\"rolled_back\""));
  }

  @Test
  void aModThatKeepsNamingNewPlacesEndsAfterEveryUnitIsBesideOne() throws IOException {
    receiptFiles.appliedReceipt(
        oneCellUnits(new Position(0, 0, 0), new Position(3, 0, 0), new Position(6, 0, 0)), "row");
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(STONE, AIR, AIR, STONE, AIR, AIR, STONE));
      live.on(POST, queued(keyOf(SECOND), 3), queued(keyOf(THIRD), 2), queued(keyOf(FOURTH), 1));
      live.on(
          lookupRoute(keyOf(SECOND)),
          failed(keyOf(SECOND), 3, FailureCode.SUPPORT_REMOVED, new Position(6, 1, 0)));
      live.on(
          lookupRoute(keyOf(THIRD)),
          failed(keyOf(THIRD), 2, FailureCode.SUPPORT_REMOVED, new Position(0, 1, 0)));
      live.on(
          lookupRoute(keyOf(FOURTH)),
          failed(keyOf(FOURTH), 1, FailureCode.SUPPORT_REMOVED, new Position(3, 1, 0)));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(0, outcome.cells());
      assertEquals(
          List.of(
              new LeftCell(0, 0, 0, LeftCause.SUPPORT),
              new LeftCell(3, 0, 0, LeftCause.SUPPORT),
              new LeftCell(6, 0, 0, LeftCause.SUPPORT)),
          outcome.left());
      assertEquals(List.of(3, 2, 1), cellsOfEachTransaction(live));
    }
  }

  @Test
  void aChangedCellBesideAPlaceIsReportedAsChangedAndNotAsSupport() throws IOException {
    receiptFiles.appliedReceipt(
        oneCellUnits(new Position(0, 0, 0), new Position(2, 0, 0), new Position(8, 0, 0)), "row");
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      // A player changed the middle cell and put a torch between it and the first.
      live.on(SNAPSHOT, snapshot(STONE, AIR, PLANKS, AIR, AIR, AIR, AIR, AIR, STONE));
      live.on(POST, queued(keyOf(SECOND), 2), queued(keyOf(THIRD), 1));
      live.on(
          lookupRoute(keyOf(SECOND)),
          failed(keyOf(SECOND), 2, FailureCode.SUPPORT_REMOVED, new Position(1, 0, 0)));
      live.on(lookupRoute(keyOf(THIRD)), done(keyOf(THIRD), 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(
              new LeftCell(0, 0, 0, LeftCause.SUPPORT), new LeftCell(2, 0, 0, LeftCause.CHANGED)),
          outcome.left());
    }
  }

  @Test
  void listsTheCellsLeftByYThenZThenX() throws IOException {
    var lowX = new Position(1, 0, 2);
    var lowZ = new Position(2, 0, 1);
    receiptFiles.appliedReceipt(oneCellUnits(lowX, lowZ, new Position(0, 0, 0)), "row");
    siteFiles.liveRecord();
    String key = keyOf(SECOND);

    try (var live = siteFiles.liveMod()) {
      // Two changed cells at one y that differ in both x and z, so that no order of the other
      // two coordinates gives the same list.
      var contents = new LinkedHashMap<Position, String>();
      contents.put(new Position(0, 0, 0), STONE);
      contents.put(lowX, PLANKS);
      contents.put(lowZ, PLANKS);
      live.on(SNAPSHOT, world(contents));
      live.on(POST, queued(key, 1));
      live.on(lookupRoute(key), done(key, 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(
              new LeftCell(2, 0, 1, LeftCause.CHANGED), new LeftCell(1, 0, 2, LeftCause.CHANGED)),
          outcome.left());
    }

    receiptFiles.assertStoreReads();
  }
}
