package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.ended;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TxFixtures.AIR;
import static org.assemblyengine.sync.core.TxFixtures.STONE;
import static org.assemblyengine.sync.core.TxFixtures.WORLD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.TransactionRequest;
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

  private static byte[] withWater(TransactionRequest request) {
    String body = new String(request.toBytes(), StandardCharsets.UTF_8);
    return body.replace(
            "\"write\":", "\"running_water_of\":\"" + Harness.idOf(KEY) + "\",\"write\":")
        .getBytes(StandardCharsets.UTF_8);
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
      assertEquals(202, mod.post(withWater(inverse(apply))).status());
      game.tickUntil(() -> mod.state(UNDO).written() == 4096);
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
          org.assemblyengine.sync.protocol.FailureCode.EXPECTATION_FAILED,
          TransactionTestSupport.failureOf(mod.state(UNDO)).code());
      assertEquals(AIR, game.memoryAt(WORLD, 0, 5, 0));
      assertEquals(water(1), game.memoryAt(WORLD, 0, 6, 0));
    }
  }
}
