package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.ended;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TxFixtures.AIR;
import static org.assemblyengine.sync.core.TxFixtures.DIRT;
import static org.assemblyengine.sync.core.TxFixtures.STONE;
import static org.assemblyengine.sync.core.TxFixtures.WORLD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// A rollback crosses a batch boundary while water drains through the cleared cells.
class RunningWaterRollbackTest {
  private static final String UNDO = "site-a:rollback:0002";

  private static Content water(int level) {
    return new Content.Plain("minecraft:water", Map.of("level", Integer.toString(level)));
  }

  private static FakeGame world(TransactionRequest apply) {
    Registry base = TxFixtures.registry();
    var blocks = new LinkedHashMap<>(base.blocks());
    var levels = IntStream.range(0, 16).mapToObj(Integer::toString).toList();
    blocks.put(
        "minecraft:water",
        RegistryFixtures.family(
            new Registry.States(Map.of("level", levels), Map.of("level", "0"))));
    return TransactionTestSupport.worldFor(apply)
        .full(WORLD, -2, -2, 5, 5)
        .registry(new Registry(base.game(), base.mods(), blocks));
  }

  private static TransactionRequest clear() {
    List<Cell> floor =
        IntStream.range(0, 4096).mapToObj(i -> TxFixtures.over(i % 64, 5, i / 64, AIR)).toList();
    return TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(0, 6, 0, AIR)), floor));
  }

  private static TransactionRequest inverse(TransactionRequest apply) {
    var units = new ArrayList<List<Cell>>();
    for (List<Cell> unit : apply.units()) {
      var cells = new ArrayList<Cell>();
      for (Cell cell : unit) {
        cells.add(new Cell(cell.at(), cell.write(), cell.expect()));
      }
      Collections.reverse(cells);
      units.add(cells);
    }
    Collections.reverse(units);
    return TxFixtures.request(UNDO, units);
  }

  private static TransactionRequest withWater(TransactionRequest request) {
    var id = Optional.of(Harness.idOf(KEY));
    var units =
        request.units().stream()
            .map(unit ->
                unit.stream()
                    .map(cell -> new Cell(cell.at(), cell.expect(), cell.write(), id))
                    .toList())
            .toList();
    return TxFixtures.request(request.key(), units);
  }

  @Test
  void legacyRequestsCannotUseEitherExtension() {
    var apply = twoCells();
    try (var mod = Harness.over(world(apply))) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      String path = "/v1/transactions/" + Harness.idOf(KEY);
      var body = ByteBuffer.wrap(withWater(inverse(apply)).toBytes());
      String key = "Bearer " + Fixtures.KEY;
      for (List<String> headers : List.of(List.<String>of(), List.of("0.3.0"))) {
        var lookup = new Request("GET", path, "inverse=true", key, ByteBuffer.allocate(0), headers);
        var answer = mod.routes.handle(lookup);
        assertEquals(400, answer.status());
        assertEquals(
            List.of(new Place.Parameter("inverse")),
            Fixtures.refusal(answer, Route.GET_TRANSACTION).places());
        var post = new Request("POST", "/v1/transactions", "", key, body, headers);
        var refusal = mod.routes.handle(post);
        assertEquals(400, refusal.status());
        assertEquals(
            List.of(new Place.Member("/units/0/0/running_water_of")),
            Fixtures.refusal(refusal, Route.CREATE_TRANSACTION).places());
      }
      var repeated =
          new Request("POST", "/v1/transactions", "", key, body, List.of("0.4.0", "0.4.0"));
      assertEquals(400, mod.routes.handle(repeated).status());
      assertEquals(404, mod.get(Harness.idOf(UNDO)).status());
      assertEquals(202, mod.postInverse(withWater(inverse(apply))).status());
    }
  }

  @Test
  void aLostOrReplacedJournalLineCannotAuthorizeAnInverse() throws IOException {
    var apply = twoCells();
    try (var mod = Harness.over(world(apply))) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      String id = Harness.idOf(KEY);
      var lookup =
          new Request(
              "GET",
              "/v1/transactions/" + id,
              "inverse=true",
              "Bearer " + Fixtures.KEY,
              ByteBuffer.allocate(0),
              List.of("0.4.0"));
      assertEquals(200, mod.routes.handle(lookup).status());
      var path = mod.game.journalDirectory().resolve(JournalLines.fileOf(id));
      Files.delete(path);
      assertEquals(409, mod.routes.handle(lookup).status());
      assertEquals(200, mod.get(id).status());
      Files.writeString(path, "{}\n");
      assertEquals(409, mod.routes.handle(lookup).status());
      assertEquals(422, mod.postInverse(withWater(inverse(apply))).status());
      assertEquals(202, mod.post(inverse(apply)).status());
      mod.game.tickUntil(() -> ended(mod.state(UNDO)));
      assertInstanceOf(Progress.Done.class, mod.state(UNDO).progress());
    }
  }

  @Test
  void waterArrivesBeforeTheCheckAndDrainsBeforeTheSecondBatch() {
    TransactionRequest apply = clear();
    FakeGame game = world(apply);
    try (var mod = Harness.over(game)) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress(), mod.state(KEY).toString());
      game.change(WORLD, 0, 6, 0, water(11));
      assertEquals(202, mod.postInverse(withWater(inverse(apply))).status());
      game.tickUntil(() -> mod.state(UNDO).written() == 4096);
      var info = mod.routes.handle(Fixtures.get("/v1/info"));
      assertTrue(info.body().contains("\"protocol\":\"0.3.0\""), info.body());
      var competing = TxFixtures.request("site-b:apply:0001", apply.units());
      var busy = mod.post(competing);
      assertEquals(409, busy.status());
      assertEquals(
          RefusalCode.TRANSACTION_ACTIVE, Fixtures.refusal(busy, Route.CREATE_TRANSACTION).code());
      assertEquals(404, mod.get(Harness.idOf(competing.key())).status());
      game.change(WORLD, 0, 6, 0, AIR);
      game.tickUntil(() -> ended(mod.state(UNDO)));
      assertInstanceOf(Progress.Done.class, mod.state(UNDO).progress());
      assertEquals(4097, mod.state(UNDO).written());
      assertEquals(STONE, game.memoryAt(WORLD, 0, 6, 0));
    }
  }

  @Test
  void anExactRollbackFailsWhenWaterArrivesAfterTheFirstBatch() {
    TransactionRequest apply = clear();
    FakeGame game = world(apply);
    try (var mod = Harness.over(game)) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      assertEquals(202, mod.post(inverse(apply)).status());
      game.tickUntil(() -> mod.state(UNDO).written() == 4096);
      game.change(WORLD, 0, 6, 0, water(1));
      game.tickUntil(() -> ended(mod.state(UNDO)));
      assertEquals(
          FailureCode.EXPECTATION_FAILED, TransactionTestSupport.failureOf(mod.state(UNDO)).code());
      assertEquals(AIR, game.memoryAt(WORLD, 0, 5, 0));
      assertEquals(water(1), game.memoryAt(WORLD, 0, 6, 0));
    }
  }

  /// The first unit holds falling water at its write, and the second has yet to be checked again.
  private static FakeGame begin(Harness mod, TransactionRequest apply) {
    FakeGame game = mod.game;
    assertEquals(202, mod.post(apply).status());
    runToEnd(mod);
    game.change(WORLD, 0, 5, 0, water(12));
    assertEquals(202, mod.postInverse(withWater(inverse(apply))).status());
    game.tickUntil(() -> mod.state(UNDO).written() == 1);
    return game;
  }

  private static TransactionRequest twoCells() {
    return TxFixtures.request(
        KEY,
        List.of(
            List.of(TxFixtures.over(1, 5, 0, water(7))), List.of(TxFixtures.over(0, 5, 0, AIR))));
  }

  @Test
  void aSourceOrPlacedBlockStopsTheSecondBatchAndRestoresTheActualLevel() {
    for (Content changed : List.of(water(0), DIRT)) {
      var apply = twoCells();
      try (var mod = Harness.over(world(apply).nanosPerReading(TransactionTestSupport.TWENTY_MS))) {
        FakeGame game = begin(mod, apply);
        game.change(WORLD, 1, 5, 0, changed);
        game.tickUntil(() -> ended(mod.state(UNDO)));
        var failure = TransactionTestSupport.failureOf(mod.state(UNDO));
        assertEquals(FailureCode.EXPECTATION_FAILED, failure.code());
        assertEquals(List.of(new Place.AtCell(new Position(1, 5, 0))), failure.places());
        assertEquals(water(12), game.memoryAt(WORLD, 0, 5, 0));
        assertEquals(changed, game.memoryAt(WORLD, 1, 5, 0));
        assertEquals(List.of(), ExecutionTestFixtures.skippedOf(mod.state(UNDO)));
        TransactionTestSupport.assertQuiet(mod);
      }
    }
  }

  @Test
  void aRestartRestoresTheActualLevelAndTheNextAttemptCanUseTheSameApply() throws IOException {
    var apply = twoCells();
    FakeGame game = world(apply).nanosPerReading(TransactionTestSupport.TWENTY_MS);
    try (var first = Harness.over(game)) {
      begin(first, apply);
      game.change(WORLD, 1, 5, 0, water(3));
      game.save(first.transactions.fence);
      first.kill();
    }
    try (var restarted = Harness.over(game)) {
      assertEquals(
          FailureCode.STOPPED, TransactionTestSupport.failureOf(restarted.state(UNDO)).code());
      assertEquals(water(12), game.memoryAt(WORLD, 0, 5, 0));
      assertEquals(water(3), game.memoryAt(WORLD, 1, 5, 0));
      assertEquals(409, restarted.postInverse(withWater(inverse(apply))).status());
      var retry = TxFixtures.request("site-a:rollback:0003", inverse(apply).units());
      assertEquals(202, restarted.postInverse(withWater(retry)).status());
      game.tickUntil(() -> ended(restarted.state(retry.key())));
      assertInstanceOf(Progress.Done.class, restarted.state(retry.key()).progress());
      assertEquals(STONE, game.memoryAt(WORLD, 0, 5, 0));
      assertEquals(STONE, game.memoryAt(WORLD, 1, 5, 0));
    }
  }

  @Test
  void aClientCannotRelaxAnApplyOrSubstituteAnotherWriteOrPosition() {
    var apply = twoCells();
    FakeGame game = world(apply);
    try (var mod = Harness.over(game)) {
      var inverse = withWater(inverse(apply));
      assertEquals(422, mod.postInverse(inverse).status());
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      int writes = game.writes().size();
      var id = Optional.of(TransactionState.idOf(KEY));
      var position = new Position(0, 5, 0);
      for (Cell cell :
          List.of(
              new Cell(position, AIR, DIRT, id),
              new Cell(new Position(2, 5, 0), AIR, STONE, id),
              new Cell(position, STONE, AIR, id),
              new Cell(position, water(8), STONE, id),
              new Cell(position, AIR, STONE, Optional.of(TransactionState.idOf("other"))))) {
        assertEquals(
            422, mod.postInverse(TxFixtures.request(UNDO, List.of(List.of(cell)))).status());
      }
      assertEquals(writes, game.writes().size());
      assertEquals(202, mod.postInverse(inverse).status());
      game.tickUntil(() -> ended(mod.state(UNDO)));
      assertInstanceOf(Progress.Done.class, mod.state(UNDO).progress());
    }
  }

  @Test
  void aProtectedCellStillRefusesTheInverseBeforeAnyWrite() {
    var apply = twoCells();
    FakeGame game = world(apply);
    try (var mod = Harness.over(game)) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      var at = new Position(0, 5, 0);
      var protection = new ProtectionList("harbor", List.of(new Box(WORLD, at, at)), 1);
      assertEquals(200, mod.put(protection).status());
      var reply = mod.postInverse(withWater(inverse(apply)));
      assertEquals(422, reply.status());
      assertEquals(AIR, game.memoryAt(WORLD, 0, 5, 0));
      assertEquals(water(7), game.memoryAt(WORLD, 1, 5, 0));
    }
  }

  @Test
  void aSourceFailsBeforeTheFirstWriteEvenWhenWaterLevelsAreMasked() {
    var apply = twoCells();
    FakeGame game = world(apply);
    try (var mod = Harness.over(game)) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      int writes = game.writes().size();
      game.change(WORLD, 1, 5, 0, water(0));
      var masks = Map.of("minecraft:water", TxFixtures.masking("level"));
      var inverse = TxFixtures.request(UNDO, masks, withWater(inverse(apply)).units());
      assertEquals(202, mod.postInverse(inverse).status());
      game.tickUntil(() -> ended(mod.state(UNDO)));
      assertEquals(
          FailureCode.EXPECTATION_FAILED, TransactionTestSupport.failureOf(mod.state(UNDO)).code());
      assertEquals(writes, game.writes().size());
      assertEquals(water(0), game.memoryAt(WORLD, 1, 5, 0));
    }
  }

  @Test
  void aSourceWriteCannotBeRelaxedEvenWithACompletedApply() {
    var apply = TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(0, 5, 0, water(0)))));
    try (var mod = Harness.over(world(apply))) {
      assertEquals(202, mod.post(apply).status());
      runToEnd(mod);
      assertEquals(422, mod.postInverse(withWater(inverse(apply))).status());
      assertEquals(water(0), mod.game.memoryAt(WORLD, 0, 5, 0));
    }
  }
}
