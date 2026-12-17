package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.layered;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises rollback eligibility with support evidence from two completed apply requests.
class FallingSupportRollbackTest {
  private static final Path VANILLA =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "vanilla-walls");
  private static final Path PACK =
      Path.of(
          ".ae/components/23e766036b77b78251aa2005223cdebfc243999f3b42ddd9902f227f81e5bfe7.jar");
  private static final Position FLOOR = new Position(0, 0, 0);
  private static final Position SAND = new Position(0, 1, 0);
  private static final Content SAND_BLOCK = new Content.Plain("minecraft:sand", Map.of());

  @TempDir Path site;

  @Test
  void aLaterFallingBlockRefusesRollbackOfItsFloorBeforeAnyRequest() throws IOException {
    lockPhysics();
    var files = new ApplyFiles(site);
    var plans = new ApplyPlans(files);
    var world =
        new WorldImage(
            snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(layered(new ChunkPos(0, 0), AIR))));
    String floor = plans.plan("minecraft:stone");

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      new ApplyServers(files)
          .agreeing(
              plans.registry,
              sandbox,
              live,
              state(floor + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, floor, "sandbox", ApplyMode.APPLY));
      world.execute(posted(sandbox, 0));
      assertEquals(STONE, world.at(FLOOR));

      String sand = planSand(plans, files, world.snapshot(2));
      sandbox
          .on("GET /v1/registry", answer(plans.registry))
          .on("POST /v1/transactions", state(sand + ":" + id(2), 2, 202, 2, new Progress.Done(3)));
      var beforeDryRun = files.files();
      assertInstanceOf(
          ApplyOutcome.Rehearsed.class, apply(site, sand, "sandbox", ApplyMode.DRY_RUN));
      assertEquals(beforeDryRun, files.files());
      assertEquals(1, sandbox.posted().size());
      assertEquals(1, sandbox.puts().size());

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, sand, "sandbox", ApplyMode.APPLY));
      world.execute(posted(sandbox, 1));
      assertEquals(SAND_BLOCK, world.at(SAND));

      sandbox.on(
          "POST /v1/transactions", state(floor + ":" + id(3), 2, 202, 2, new Progress.Done(4)));
      var beforeRollback = files.files();
      var requests = sandbox.requests();
      var rollback = new Rollbacker(site).rollBack(id(1), "servers.json", "sandbox");

      var declined = assertInstanceOf(RollbackOutcome.Declined.class, rollback);
      assertEquals(List.of("AE6009 dependent"), ApplyReplies.described(declined.findings()));
      assertEquals(id(2), declined.placedAt());
      // The higher sand block stands on a cell of the same request. Only the floor is external.
      assertTrue(files.receipt(id(2)).contains("\"supports\":[[0,0,0]]"));
      assertEquals(requests, sandbox.requests());
      assertEquals(beforeRollback, files.files());
    }
  }

  private void lockPhysics() throws IOException {
    Files.createDirectories(site.resolve(PACK).getParent());
    Files.copy(VANILLA.resolve(PACK), site.resolve(PACK));
    Files.copy(VANILLA.resolve("ae.lock"), site.resolve("ae.lock"));
  }

  private static String planSand(ApplyPlans plans, ApplyFiles files, Snapshot snapshot)
      throws IOException {
    files.write(
        "sand.ae",
        """
        cells sand {
          box = {
            min = [0, 1, 0]
            max = [0, 2, 0]
          }
          block = "minecraft:sand"
        }
        """);
    String plan = plans.publish(snapshot, Map.of(SAND_BLOCK.block(), family(ApplyPlans.NO_STATES)));
    assertFalse(files.readPlan(plan).blocking());
    assertTrue(plans.registry.blocks().get(SAND_BLOCK.block()).traits().support().isEmpty());
    return plan;
  }

  private static TransactionRequest posted(ScriptedMod sandbox, int index) {
    return (TransactionRequest)
        assertInstanceOf(
                Parsed.Accepted.class, TransactionRequest.read(sandbox.posted().get(index)))
            .value();
  }
}
