package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.SETTINGS;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.info;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that an apply records the order in which a rollback sends the units of its request and that
/// a rollback follows it: a bank the apply cleared beside water it replaced comes back before the
/// water, and each stage of a staged plan records an order over its own request.
class ApplyRollbackOrderTest {
  private static final Content WATER = new Content.Plain("minecraft:water", Map.of());
  private static final String CELLS =
      """
      cells bank {
        box = {
          min = [X, 0, 0]
          max = [X, 0, 0]
        }
        block = "minecraft:air"
      }
      cells pool {
        box = {
          min = [P, 0, 0]
          max = [P, 0, 0]
        }
        block = "minecraft:stone"
      }
      """;

  @TempDir Path site;

  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;

  @BeforeEach
  void beginTheSite() {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);
  }

  // Plans a bank of stone at x 1 that is cleared and a pool of water at x 2 that is replaced with
  // stone, over a snapshot that holds them, and returns the plan's id.
  private String planBankBesideWater() throws IOException {
    files.write("site.ae", ApplyPlans.SITE);
    files.write("cells.ae", CELLS.replace("X", "1").replace("P", "2"));

    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(AIR, STONE, WATER),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(0, 256 * 16 - 3)));

    return plans.publish(snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));
  }

  // The x of the first cell of each unit of a request body, in order.
  private static List<Long> sentUnits(byte[] body) {
    var request = assertInstanceOf(Parsed.Accepted.class, TransactionRequest.read(body)).value();

    var xs = new ArrayList<Long>();
    for (List<Cell> unit : ((TransactionRequest) request).units()) {
      xs.add(unit.getFirst().at().x());
    }

    return xs;
  }

  private String receipt(int number) throws IOException {
    return files.receipt(id(number));
  }

  @Test
  void recordsTheBankBeforeTheWaterAndARollbackSendsItInThatOrder() throws IOException {
    String planId = planBankBesideWater();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(1728100)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      var rolledBack = new Rollbacker(site).rollBack(id(1), "servers.json", "sandbox");

      assertInstanceOf(RollbackOutcome.RolledBack.class, rolledBack);
      // The apply wrote the bank at x 1 and then the pool at x 2. Plain reverse order would send
      // the water back first, and it would flow into the bank's cell.
      assertTrue(receipt(1).contains("\"rollback_order\":[0,1]"), receipt(1));
      assertEquals(List.of(1L, 2L), sentUnits(sandbox.posted().get(0)));
      assertEquals(List.of(1L, 2L), sentUnits(sandbox.posted().get(1)));
      assertTrue(receipt(2).contains("\"rolls_back\":\"r-000000000001\""), receipt(2));
    }
  }

  @Test
  void aLiveApplyRecordsTheSameOrder() throws IOException {
    String planId = planBankBesideWater();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      new ApplyReview(files).noted(planId, "an image");
      servers.liveServers(sandbox, live);
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728003)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "live", ApplyMode.APPLY));

      // The live route prepares its receipt apart from the sandbox's, so it passes the order on
      // itself. Plain reverse order would put the water back first, into the bank's cell.
      assertTrue(Files.exists(site.resolve("receipts/" + id(1) + "/review.json")));
      assertEquals(List.of(1L, 2L), sentUnits(live.posted().get(0)));
      assertTrue(receipt(1).contains("\"rollback_order\":[0,1]"), receipt(1));
    }
  }

  @Test
  void recordsAnOrderOverEachStagesOwnRequest() throws IOException {
    files.write("site.ae", ApplyPlans.SITE);
    files.write("first.ae", CELLS.replace("X", "1").replace("P", "2"));
    files.write(
        "second.ae",
        CELLS
            .replace("X", "4")
            .replace("P", "5")
            .replace("bank", "bank2")
            .replace("pool", "pool2"));
    plans.stage = OptionalInt.of(2);

    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(AIR, STONE, WATER),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(0, 256 * 16 - 6)));
    String planId = plans.publish(snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(1728004)));

      var staged =
          assertInstanceOf(
              ApplyOutcome.Staged.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // The positions count in each stage's own units, so each stage's bank comes before its pool.
      assertEquals(2, staged.sent().size());
      assertEquals(List.of(1L, 2L), sentUnits(sandbox.posted().get(0)));
      assertEquals(List.of(4L, 5L), sentUnits(sandbox.posted().get(1)));
      assertTrue(receipt(1).contains("\"rollback_order\":[0,1]"), receipt(1));
      assertTrue(receipt(2).contains("\"rollback_order\":[0,1]"), receipt(2));
    }
  }
}
