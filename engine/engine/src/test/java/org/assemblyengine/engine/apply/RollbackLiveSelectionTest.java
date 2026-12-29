package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackLiveReplies.done;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.failed;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.queued;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.world;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins which of its two selections a live rollback sends when soil has turned: the exact one,
/// which takes turned soil as read, or the proven one, which takes running water wherever the apply
/// wrote air. Units are dug cells, that the apply turned from stone to air, and laid cells, that it
/// turned from air to dirt and that have since grown grass.
class RollbackLiveSelectionTest {
  private static final String SNAPSHOT = "GET /v1/snapshot";
  private static final String POST = "POST /v1/transactions";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String THIRD = "r-000000000003";

  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());
  private static final Content GRASS =
      new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));

  private static final String HELD_GRASS =
      "{\"block\":\"minecraft:grass_block\",\"properties\":{\"snowy\":\"false\"}}";
  private static final String HELD_WATER =
      "{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"8\"}}";

  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;
  private final List<Finding> warnings = new ArrayList<>();

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  @Test
  void aTieGoesToTheProvenSelection() throws IOException {
    StoredReceipt applied = applied(List.of(dug(0), laid(10)));

    try (var live = liveMod(Info.PROTOCOL, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(10)));
      takes(live, 1);

      var outcome = rolledBack(siteFiles.rollBack(FIRST));

      assertEquals(List.of(left(10, LeftCause.CHANGED)), outcome.left());
      assertEquals(Set.of(proven(0)), cells(sent(live, 0)));
      assertEquals(1, live.posted().size());
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void aLargeFloodedUnitIsRestoredAndTheTurnedCellBesideItIsLeft() throws IOException {
    StoredReceipt applied = applied(List.of(dug(0, 1, 2, 3, 4), laid(10)));

    try (var live = liveMod(Info.PROTOCOL, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(10)));
      takes(live, 5);

      var outcome = rolledBack(siteFiles.rollBack(FIRST));

      assertEquals(List.of(left(10, LeftCause.CHANGED)), outcome.left());
      assertEquals(
          Set.of(proven(0), proven(1), proven(2), proven(3), proven(4)), cells(sent(live, 0)));
    }
  }

  @Test
  void manyTurnedCellsAreRestoredAndTheOneFloodedCellBesideThemIsLeft() throws IOException {
    StoredReceipt applied = applied(List.of(dug(0), laid(10), laid(11), laid(12), laid(13)));

    try (var live = liveMod(Info.PROTOCOL, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(10, 11, 12, 13)));
      takes(live, 4);

      var outcome = rolledBack(siteFiles.rollBack(FIRST));

      assertEquals(List.of(left(0, LeftCause.CHANGED)), outcome.left());
      assertEquals(Set.of(exact(10), exact(11), exact(12), exact(13)), cells(sent(live, 0)));
      assertEquals(0, lookups(live));
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void anAttemptInTheExactSelectionCanBeFollowedByOneInTheProven() throws IOException {
    StoredReceipt applied = applied(List.of(dug(0), laid(8, 9, 10, 11, 12)));

    try (var live = liveMod(Info.PROTOCOL, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(8, 9, 10, 11, 12)));
      failsSupportThenTakes(live, 5, new Position(8, 1, 0), 1);

      var outcome = rolledBack(siteFiles.rollBack(FIRST));

      assertEquals(THIRD, outcome.receiptId());
      assertEquals(
          IntStream.rangeClosed(8, 12).mapToObj(x -> left(x, LeftCause.CHANGED)).toList(),
          outcome.left());
      assertEquals(
          Set.of(exact(8), exact(9), exact(10), exact(11), exact(12)), cells(sent(live, 0)));
      assertEquals(Set.of(proven(0)), cells(sent(live, 1)));
    }
  }

  // Both selections of the first read leave one cell, and so does the exact selection of the
  // second.
  @Test
  void anAttemptThatLeavesAsManyCellsAsTheFailedOneIsSentWhenItHoldsOtherCells()
      throws IOException {
    StoredReceipt applied = applied(List.of(dug(0), laid(10)));

    try (var live = liveMod(Info.PROTOCOL, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(10)));
      failsSupportThenTakes(live, 1, new Position(0, 1, 0), 1);

      var outcome = rolledBack(siteFiles.rollBack(FIRST));

      assertEquals(THIRD, outcome.receiptId());
      assertEquals(List.of(left(0, LeftCause.CHANGED)), outcome.left());
      assertEquals(Set.of(proven(0)), cells(sent(live, 0)));
      assertEquals(Set.of(exact(10)), cells(sent(live, 1)));
    }

    receiptFiles.assertStoreReads();
  }

  @Test
  void anOlderModTakesTheExactSelectionWhereTheProvenOneWasChosen() throws IOException {
    StoredReceipt applied = applied(List.of(dug(0, 1, 2, 3, 4), laid(10), dug(12)));

    try (var live = liveMod(Info.PROTOCOL_WITHOUT_RUNNING_WATER, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(10)));
      failsExpectation(live, 2, 12);

      var outcome = siteFiles.rollBack(FIRST);

      assertEquals(List.of("AE6007 expectation_failed"), refusal(outcome));
      assertEquals(exactRequest(), sent(live, 0));
      assertEquals(0, lookups(live));
    }
  }

  @Test
  void aMissingRecordTakesTheExactSelectionWhereTheProvenOneWasChosen() throws IOException {
    applied(List.of(dug(0, 1, 2, 3, 4), laid(10), dug(12)));

    try (var live = siteFiles.liveMod(Info.PROTOCOL)) {
      siteFiles.liveRecord();
      live.on(
          lookupRoute(keyOf(FIRST)),
          RollbackReplies.refusal(
              404, RefusalCode.TRANSACTION_UNKNOWN, "No transaction has this id."));
      live.on(SNAPSHOT, held(List.of(0), List.of(10)));
      failsExpectation(live, 2, 12);

      var outcome =
          new Rollbacker(site, warnings::addAll).rollBack(FIRST, "servers.json", "sandbox");

      assertEquals(List.of("AE6007 expectation_failed"), refusal(outcome));
      assertEquals(List.of("AE6021 no_record"), RollbackReplies.described(warnings));
      assertEquals(exactRequest(), sent(live, 0));
    }
  }

  @Test
  void anOversizedInverseTakesTheExactSelectionWhereTheProvenOneWasChosen() throws IOException {
    StoredReceipt applied = applied(List.of(dug(0, 1, 2, 3, 4), laid(10), dug(12)));

    try (var live = liveMod(Info.PROTOCOL, applied)) {
      live.on(SNAPSHOT, held(List.of(0), List.of(10)));
      failsExpectation(live, 2, 12);
      var rollback = new Rollbacker(site, warnings::addAll, exactRequest().toBytes().length);

      var outcome = rollback.rollBack(FIRST, "servers.json", "sandbox");

      assertEquals(List.of("AE6007 expectation_failed"), refusal(outcome));
      assertEquals(List.of("AE6021 too_large"), RollbackReplies.described(warnings));
      assertEquals(exactRequest(), sent(live, 0));
    }
  }

  // The inverse, as read, of the laid cell and the dry dug cell that the exact selection sends when
  // the five cells of the other dug unit are under water.
  private static TransactionRequest exactRequest() {
    return new TransactionRequest(
        keyOf(SECOND),
        "minecraft:overworld",
        1728600,
        Map.of(),
        List.of(List.of(new Cell(at(12), AIR, STONE)), List.of(exact(10))));
  }

  private static List<Cell> dug(int... xs) {
    return IntStream.of(xs).mapToObj(x -> new Cell(at(x), STONE, AIR)).toList();
  }

  private static List<Cell> laid(int... xs) {
    return IntStream.of(xs).mapToObj(x -> new Cell(at(x), AIR, DIRT)).toList();
  }

  // The inverse of a laid cell that has grown grass.
  private static Cell exact(int x) {
    return new Cell(at(x), GRASS, AIR);
  }

  // The inverse of a dug cell that names the apply.
  private static Cell proven(int x) {
    return new Cell(at(x), AIR, STONE, Optional.of(TransactionState.idOf(keyOf(FIRST))));
  }

  private static Position at(int x) {
    return new Position(x, 0, 0);
  }

  private static LeftCell left(int x, LeftCause cause) {
    return new LeftCell(x, 0, 0, cause);
  }

  // Writes the apply receipt of the units given, done and merged.
  private StoredReceipt applied(List<List<Cell>> units) throws IOException {
    return receiptFiles.appliedReceipt(
        id -> new TransactionRequest(keyOf(id), "minecraft:overworld", 1728600, Map.of(), units),
        "floor");
  }

  // A live mod of the protocol given that holds the record of the apply.
  private ScriptedMod liveMod(String protocol, StoredReceipt applied) throws IOException {
    siteFiles.liveRecord();
    ScriptedMod live = siteFiles.liveMod(protocol);
    live.on(
        lookupRoute(keyOf(FIRST)),
        RollbackReplies.reply(200, RollbackReceipts.done(applied, 1728003).result().orElseThrow()));

    return live;
  }

  // The world with air everywhere but water at the flooded cells and grass at the grown ones.
  private static Reply held(List<Integer> flooded, List<Integer> grown) {
    var held = new LinkedHashMap<Position, String>();
    flooded.forEach(x -> held.put(at(x), HELD_WATER));
    grown.forEach(x -> held.put(at(x), HELD_GRASS));

    return world(held);
  }

  // The mod does the one rollback transaction, of the cells given.
  private static void takes(ScriptedMod live, int cells) {
    live.on(POST, queued(keyOf(SECOND), cells))
        .on(lookupRoute(keyOf(SECOND)), done(keyOf(SECOND), cells));
  }

  // The mod fails a first transaction for a block that would lose its support at the place, and
  // does a second one.
  private static void failsSupportThenTakes(
      ScriptedMod live, int firstCells, Position place, int secondCells) {
    live.on(POST, queued(keyOf(SECOND), firstCells), queued(keyOf(THIRD), secondCells))
        .on(
            lookupRoute(keyOf(SECOND)),
            failed(keyOf(SECOND), firstCells, FailureCode.SUPPORT_REMOVED, place))
        .on(lookupRoute(keyOf(THIRD)), done(keyOf(THIRD), secondCells));
  }

  // The mod fails the one rollback transaction at the cell at `x`.
  private static void failsExpectation(ScriptedMod live, int cells, int x) {
    live.on(POST, queued(keyOf(SECOND), cells))
        .on(
            lookupRoute(keyOf(SECOND)),
            failed(keyOf(SECOND), cells, FailureCode.EXPECTATION_FAILED, at(x)));
  }

  private static RollbackOutcome.RolledBack rolledBack(RollbackOutcome outcome) {
    return assertInstanceOf(RollbackOutcome.RolledBack.class, outcome);
  }

  // The nth transaction the live server was sent.
  private static TransactionRequest sent(ScriptedMod live, int n) {
    var read = TransactionRequest.read(live.posted().get(n));

    return (TransactionRequest) assertInstanceOf(Parsed.Accepted.class, read).value();
  }

  private static Set<Cell> cells(TransactionRequest request) {
    return request.units().stream().flatMap(List::stream).collect(Collectors.toSet());
  }

  private static long lookups(ScriptedMod live) {
    return live.requests().stream()
        .filter(request -> request.startsWith(lookupRoute(keyOf(FIRST))))
        .count();
  }
}
