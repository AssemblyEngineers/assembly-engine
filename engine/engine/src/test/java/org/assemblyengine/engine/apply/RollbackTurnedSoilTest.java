package org.assemblyengine.engine.apply;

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

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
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
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins a rollback over cells that the game turned between grass, mycelium and dirt by itself: what
/// it expects of them, what it still refuses and what it reads.
class RollbackTurnedSoilTest {
  private static final String SNAPSHOT = "GET /v1/snapshot";
  private static final String POST = "POST /v1/transactions";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";

  private static final Content AIR = plain("minecraft:air", Map.of());
  private static final Content STONE = plain("minecraft:stone", Map.of());
  private static final Content DIRT = plain("minecraft:dirt", Map.of());
  private static final Content GRASS = plain("minecraft:grass_block", Map.of("snowy", "false"));
  private static final Content SNOWY = plain("minecraft:grass_block", Map.of("snowy", "true"));
  private static final Content MYCELIUM = plain("minecraft:mycelium", Map.of("snowy", "false"));
  private static final Content FLOWING = plain("minecraft:water", Map.of("level", "8"));

  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  @Test
  void aSandboxExpectsTurnedSoilAsItReadsIt() throws IOException {
    applied(
        List.of(
            List.of(cell(0, AIR, GRASS)),
            List.of(cell(1, AIR, DIRT)),
            List.of(cell(2, AIR, MYCELIUM)),
            List.of(cell(3, AIR, GRASS))));

    try (var sandbox = siteFiles.doneSandbox(SECOND, 4)) {
      // Covered grass and mycelium are dirt, open dirt is grass and one grass has snow above it.
      sandbox.on(SNAPSHOT, snapshot(json(DIRT), json(GRASS), json(DIRT), json(SNOWY)));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(
              List.of(cell(3, SNOWY, AIR)),
              List.of(cell(2, DIRT, AIR)),
              List.of(cell(1, GRASS, AIR)),
              List.of(cell(0, DIRT, AIR))),
          sent(sandbox).units());
      assertEquals(1, reads(sandbox));
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void aSandboxUsesTheObservedLeafDistanceAndRestoresTheOriginalBlock() throws IOException {
    var written = plain("minecraft:oak_leaves", Map.of("distance", "7", "persistent", "true"));
    var observed = plain("minecraft:oak_leaves", Map.of("distance", "1", "persistent", "true"));
    applied(List.of(List.of(cell(0, STONE, written))));

    try (var sandbox = siteFiles.doneSandbox(SECOND, 1)) {
      sandbox.on(SNAPSHOT, snapshot(json(observed)));
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));
      assertEquals(List.of(List.of(cell(0, observed, STONE))), sent(sandbox).units());
      assertEquals(1, reads(sandbox));
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void anyOtherBlockInASoilCellFailsAsBefore() throws IOException {
    applied(List.of(List.of(cell(0, AIR, GRASS))));

    try (var sandbox = siteFiles.doneSandbox(SECOND, 1, Info.PROTOCOL)) {
      sandbox.on(SNAPSHOT, snapshot(json(STONE)));
      failsAt(sandbox, 1, 0);

      assertEquals(List.of("AE6007 expectation_failed"), refusal(siteFiles.rollBack(FIRST)));
      assertEquals(List.of(List.of(cell(0, GRASS, AIR))), sent(sandbox).units());
    }
  }

  @Test
  void turnedSoilGoesWithRunningWaterAsReadAndNoReference() throws IOException {
    appliedOverWater();

    try (var sandbox = siteFiles.doneSandbox(SECOND, 2, Info.PROTOCOL)) {
      sandbox.on(SNAPSHOT, snapshot(json(DIRT), json(FLOWING)));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(List.of(cell(1, FLOWING, STONE)), List.of(cell(0, DIRT, AIR))),
          sent(sandbox).units());
      // The apply is not looked up, since its inverse is not the one to send.
      assertEquals(
          0,
          sandbox.requests().stream().filter(r -> r.startsWith(lookupRoute(keyOf(FIRST)))).count());
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void aFailedWaterCellBesideTurnedSoilSaysThatSoilHadTurned() throws IOException {
    appliedOverWater();

    try (var sandbox = siteFiles.doneSandbox(SECOND, 2, Info.PROTOCOL)) {
      sandbox.on(SNAPSHOT, snapshot(json(DIRT), json(FLOWING)));
      failsAt(sandbox, 2, 1);

      assertEquals(
          List.of("AE6007 expectation_failed", "AE6022 changed"),
          refusal(siteFiles.rollBack(FIRST)));
    }
  }

  @Test
  void aFailedSoilCellSaysNothingAboutWater() throws IOException {
    appliedOverWater();

    try (var sandbox = siteFiles.doneSandbox(SECOND, 2, Info.PROTOCOL)) {
      sandbox.on(SNAPSHOT, snapshot(json(DIRT), json(FLOWING)));
      failsAt(sandbox, 2, 0);

      assertEquals(List.of("AE6007 expectation_failed"), refusal(siteFiles.rollBack(FIRST)));
    }
  }

  @Test
  void aFailedAirCellBesideTurnedSoilIsExplainedWhereTheApplyMarkedNoWater() throws IOException {
    applied(List.of(List.of(cell(0, AIR, GRASS)), List.of(cell(1, STONE, AIR))));

    try (var sandbox = siteFiles.doneSandbox(SECOND, 2, Info.PROTOCOL)) {
      sandbox.on(SNAPSHOT, snapshot(json(DIRT)));
      failsAt(sandbox, 2, 1);

      assertEquals(
          List.of("AE6007 expectation_failed", "AE6022 changed"),
          refusal(siteFiles.rollBack(FIRST)));
    }
  }

  // The unit holds both a turned cell and water, so each selection leaves it.
  @Test
  void aUnitWithTurnedSoilAndUnlistedWaterIsLeftAndTheRestIsProven() throws IOException {
    StoredReceipt applied =
        applied(
            List.of(
                List.of(cell(0, AIR, GRASS), cell(1, STONE, AIR)), List.of(cell(2, STONE, AIR))));
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod(Info.PROTOCOL)) {
      live.on(SNAPSHOT, snapshot(json(DIRT), json(FLOWING), json(AIR)));
      live.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.reply(
              200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));
      live.on(POST, queued(keyOf(SECOND), 1));
      live.on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), 1));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(new LeftCell(0, 0, 0, LeftCause.CHANGED), new LeftCell(1, 0, 0, LeftCause.UNIT)),
          outcome.left());
      var proven =
          new Cell(
              new Position(2, 0, 0), AIR, STONE, Optional.of(TransactionState.idOf(keyOf(FIRST))));
      assertEquals(List.of(List.of(proven)), sent(live).units());
    }
  }

  @Test
  void aLiveRollbackSendsTheUnitOfATurnedCellAndLeavesTheUnitOfAForeignBlock() throws IOException {
    applied(
        List.of(
            List.of(cell(0, AIR, GRASS), cell(1, AIR, STONE)),
            List.of(cell(2, AIR, STONE), cell(3, AIR, GRASS))));
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod()) {
      live.on(SNAPSHOT, snapshot(json(DIRT), json(STONE), json(DIRT), json(DIRT)));
      live.on(POST, queued(keyOf(SECOND), 2));
      live.on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), 2));

      var outcome = assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(
          List.of(new LeftCell(2, 0, 0, LeftCause.CHANGED), new LeftCell(3, 0, 0, LeftCause.UNIT)),
          outcome.left());
      assertEquals(
          Set.of(cell(0, DIRT, AIR), cell(1, STONE, AIR)),
          sent(live).units().stream().flatMap(List::stream).collect(Collectors.toSet()));
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void aTurnedCellInALeftUnitKeepsTheProvenInverse() throws IOException {
    StoredReceipt applied =
        applied(
            List.of(
                List.of(cell(0, AIR, GRASS), cell(1, AIR, STONE)), List.of(cell(2, STONE, AIR))));
    siteFiles.liveRecord();

    try (var live = siteFiles.liveMod(Info.PROTOCOL)) {
      live.on(SNAPSHOT, snapshot(json(DIRT), json(DIRT), json(AIR)));
      live.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.reply(
              200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));
      live.on(POST, queued(keyOf(SECOND), 1));
      live.on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), 1));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      var proven =
          new Cell(
              new Position(2, 0, 0), AIR, STONE, Optional.of(TransactionState.idOf(keyOf(FIRST))));
      assertEquals(List.of(List.of(proven)), sent(live).units());
    }
  }

  @Test
  void aRollbackWithAnUnknownAnswerIsFollowedByItsKeyWithoutReadingAgain() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(List.of(List.of(cell(0, AIR, GRASS))));
    var turned =
        new ReceiptStore.RollbackExtras(
            List.of(), new ReceiptStore.Review(Optional.empty()), Map.of(at(0), DIRT), Set.of());
    StoredReceipt rollback = store.prepareRollback(applied, "sandbox", 1728600, Map.of(), turned);
    var recorded = new TransactionState.Request.Recorded(rollback.requestFingerprint());
    var running =
        new TransactionState(rollback.sentRequest().key(), recorded, 1, 0, new Progress.Running());

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(lookupRoute(rollback.sentRequest().key()), RollbackReplies.reply(200, running));

      assertEquals(List.of("AE6014 not_ended"), refusal(siteFiles.rollBack(FIRST)));
      assertEquals(RollbackReplies.reconciling(rollback.id()), sandbox.requests());
    }
  }

  @Test
  void aCellThatDiffersOnlyUnderAMaskKeepsTheAppliesWrite() throws IOException {
    var masks = Map.of("minecraft:grass_block", new Mask(List.of("snowy"), List.of(), List.of()));
    receiptFiles.appliedReceipt(
        id ->
            new TransactionRequest(
                keyOf(id),
                "minecraft:overworld",
                1728600,
                masks,
                List.of(List.of(cell(0, AIR, GRASS)))),
        "floor");

    try (var sandbox = siteFiles.doneSandbox(SECOND, 1)) {
      sandbox.on(SNAPSHOT, snapshot(json(SNOWY)));

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(List.of(List.of(cell(0, GRASS, AIR))), sent(sandbox).units());
    }
  }

  @Test
  void aSandboxWithoutASoilCellReadsNothing() throws IOException {
    applied(List.of(List.of(cell(0, AIR, STONE))));

    try (var sandbox = siteFiles.doneSandbox(SECOND, 1)) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(FIRST));

      assertEquals(0, reads(sandbox));
    }
  }

  // Writes the apply receipt of the units given, done and merged.
  private StoredReceipt applied(List<List<Cell>> units) throws IOException {
    return receiptFiles.appliedReceipt(id -> request(id, units), "floor");
  }

  // Grass laid over air, and air over stone at a cell that the receipt marks as open to water.
  private void appliedOverWater() throws IOException {
    var store = new ReceiptStore(site);
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, "sandbox", List.of(), List.of(), List.of(), Optional.empty(), _ -> true);
    var prepared =
        store.prepare(
            inputs,
            id -> request(id, List.of(List.of(cell(0, AIR, GRASS)), List.of(cell(1, STONE, AIR)))));
    var completed = store.complete(prepared, RollbackReceipts.done(prepared, 1728003));
    IndexSites.merge(site, completed, IndexSites.plan(PLAN, store.request(completed), "floor"));
  }

  private static TransactionRequest request(String id, List<List<Cell>> units) {
    return new TransactionRequest(keyOf(id), "minecraft:overworld", 1728600, Map.of(), units);
  }

  // Has the mod take the rollback's request and fail it at the cell at `x`.
  private static void failsAt(ScriptedMod sandbox, int cells, int x) {
    sandbox.on(POST, queued(keyOf(SECOND), cells));
    sandbox.on(
        lookupRoute(keyOf(SECOND)),
        failed(keyOf(SECOND), cells, FailureCode.EXPECTATION_FAILED, at(x)));
  }

  private static Content plain(String block, Map<String, String> properties) {
    return new Content.Plain(block, properties);
  }

  private static Position at(int x) {
    return new Position(x, 0, 0);
  }

  private static Cell cell(int x, Content expect, Content write) {
    return new Cell(at(x), expect, write);
  }

  // The palette entry of a snapshot reply for a content without a payload.
  private static String json(Content content) {
    var plain = (Content.Plain) content;
    String properties =
        plain.properties().entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));

    return "{\"block\":\"" + plain.block() + "\",\"properties\":{" + properties + "}}";
  }

  private static long reads(ScriptedMod mod) {
    return mod.requests().stream().filter(request -> request.startsWith(SNAPSHOT)).count();
  }

  private static TransactionRequest sent(ScriptedMod mod) {
    assertEquals(1, mod.posted().size());
    var read = TransactionRequest.read(mod.posted().getFirst());

    return (TransactionRequest) assertInstanceOf(Parsed.Accepted.class, read).value();
  }
}
