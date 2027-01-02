package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins block-pack data loading and the family masks sent with an apply and with its rollback.
class ApplyBlockPackTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);

    planId = plans.plan("minecraft:stone");
  }

  // The block pack fixture whose site locks one block pack with one family, `minecraft:oak_fence`,
  // masked by its four side properties.
  private static final Path FENCES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "block-packs", "connections");
  private static final String FENCE_JAR =
      ".ae/components/70508d58e8f8b171c2b93b9b7f31be0e7b60edfcc25297bcc38bf82b9dab4e42.jar";
  // A lock of a component the site holds no file of, which the block pack read refuses.
  private static final String MISSING_LOCK =
      "{\"components\":{\"fixture.fences\":\"sha256:" + "0".repeat(64) + "\"},\"libraries\":{}}";

  // Lays the lock and the jar of the block pack fixture over the site.
  private void lockFences() throws IOException {
    files.write("ae.lock", Files.readString(FENCES.resolve("ae.lock"), StandardCharsets.UTF_8));

    Path jar = site.resolve(FENCE_JAR);
    Files.createDirectories(jar.getParent());
    Files.write(jar, Files.readAllBytes(FENCES.resolve(FENCE_JAR)));
  }

  // The masks of the one transaction the sandbox was sent.
  private static Map<String, Mask> sentMasks(ScriptedMod sandbox) {
    assertEquals(1, sandbox.posted().size());

    return switch (TransactionRequest.read(sandbox.posted().get(0))) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value().masks();
      case Parsed<TransactionRequest> other -> throw new AssertionError(other.toString());
    };
  }

  @Test
  void sendsTheMaskOfEachFamilyTheSitesBlockPackDataDeclares() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
      lockFences();

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // Every family the read gives, though the plan sets no fence.
      assertEquals(
          Map.of(
              "minecraft:oak_fence",
              new Mask(List.of("east", "north", "south", "west"), List.of(), List.of())),
          sentMasks(sandbox));
    }
  }

  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1");

  // Locks the checked-in vanilla pack and returns the blocks of its registry dump.
  private Map<String, Registry.Family> lockVanilla() throws IOException {
    byte[] jar = Files.readAllBytes(VANILLA.resolve("vanilla-1.20.1.jar"));
    Fingerprint fingerprint = Fingerprint.of(jar);
    Path held = site.resolve(".ae/components/" + fingerprint.digits() + ".jar");
    Files.createDirectories(held.getParent());
    Files.write(held, jar);
    files.write(
        "ae.lock",
        "{\"components\":{\"vanilla_1_20_1\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");

    var dump = Registry.read(Files.readAllBytes(VANILLA.resolve("registry-1.20.1.json")));

    return ((Parsed.Accepted<Registry>) dump).value().blocks();
  }

  // Plans a floor of oak stairs facing east over stairs facing north, with the vanilla pack locked,
  // and returns the plan's id.
  private String planTurnedStairs() throws IOException {
    var stairs = lockVanilla().get("minecraft:oak_stairs");
    var before =
        new Content.Plain(
            "minecraft:oak_stairs",
            Map.of(
                "facing", "north", "half", "bottom", "shape", "straight", "waterlogged", "false"));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(before), List.of(new SnapshotChunk.Run(0, 256 * 16)));
    files.write(
        "floor.ae",
        ApplyPlans.FLOOR.replace(
            "\"BLOCK\"", "\"minecraft:oak_stairs\"\n  properties = { facing = east }"));

    return plans.publish(
        new Snapshot(
            "minecraft:overworld", 1728000, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk)),
        Map.of("minecraft:oak_stairs", stairs));
  }

  @Test
  void leavesTheShapeOutOfTheMaskOfAStairThatTheRequestWritesOverItself() throws IOException {
    planId = planTurnedStairs();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      Map<String, Mask> masks = sentMasks(sandbox);
      assertEquals(List.of(), masks.get("minecraft:oak_stairs").properties());
      assertEquals(List.of("shape"), masks.get("minecraft:birch_stairs").properties());
    }
  }

  private static final Content SNOW_LAYER =
      new Content.Plain("minecraft:snow", Map.of("layers", "1"));
  private static final Content SNOWED_GRASS =
      new Content.Plain("minecraft:grass_block", Map.of("snowy", "true"));
  // Replaces the grass block at the origin with stone and clears the snow layer on it.
  private static final String SNOWED =
      """
      cells floor {
        box = {
          min = [0, 0, 0]
          max = [0, 0, 0]
        }
        block = "minecraft:stone"
      }
      cells cleared {
        box = {
          min = [0, 1, 0]
          max = [0, 1, 0]
        }
        block = "minecraft:air"
      }
      """;

  // Plans SNOWED over a grass block under a snow layer, with the vanilla pack locked, and returns
  // the plan's id.
  private String planSnowedGrass() throws IOException {
    var blocks = lockVanilla();
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(SNOWED_GRASS, ApplySnapshots.AIR, SNOW_LAYER),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 255),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(1, 256 * 16 - 257)));
    files.write("floor.ae", SNOWED);

    return plans.publish(
        new Snapshot(
            "minecraft:overworld", 1728000, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk)),
        Map.of(
            "minecraft:stone",
            blocks.get("minecraft:stone"),
            "minecraft:grass_block",
            blocks.get("minecraft:grass_block"),
            "minecraft:snow",
            blocks.get("minecraft:snow")));
  }

  // The cells of a transaction the sandbox was sent, in the order the game writes them, once its
  // masks are checked to leave `snowy` out of a grass block.
  private static List<Cell> sentCells(ScriptedMod sandbox, int number) {
    var request =
        assertInstanceOf(
                Parsed.Accepted.class, TransactionRequest.read(sandbox.posted().get(number)))
            .value();
    var sent = (TransactionRequest) request;

    assertEquals(
        new Mask(List.of("snowy"), List.of(), List.of()),
        sent.masks().get("minecraft:grass_block"));

    return sent.units().stream().flatMap(List::stream).toList();
  }

  // Taking the layer changes `snowy` under it before the game reaches the grass block, so the
  // expect of that cell holds only under the mask.
  @Test
  void sendsTheSnowyMaskWithAGrassBlockWrittenUnderATakenLayerAndWithItsRollback()
      throws IOException {
    planId = planSnowedGrass();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)),
          state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(3)));
      // The preflight sees the snow before the transaction takes the layer away.
      sandbox.on(
          "GET /v1/snapshot",
          RollbackLiveReplies.snapshot(
              "{\"block\":\"minecraft:grass_block\",\"properties\":{\"snowy\":\"true\"}}"));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      assertInstanceOf(
          RollbackOutcome.RolledBack.class,
          new Rollbacker(site).rollBack(id(1), "servers.json", "sandbox"));

      var snow = new Position(0, 1, 0);
      var ground = new Position(0, 0, 0);
      assertEquals(
          List.of(
              new Cell(snow, SNOW_LAYER, ApplySnapshots.AIR),
              new Cell(ground, SNOWED_GRASS, ApplySnapshots.STONE)),
          sentCells(sandbox, 0));
      assertEquals(
          List.of(
              new Cell(ground, ApplySnapshots.STONE, SNOWED_GRASS),
              new Cell(snow, ApplySnapshots.AIR, SNOW_LAYER)),
          sentCells(sandbox, 1));
    }
  }

  @Test
  void sendsNoMaskForASiteWithoutALock() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // A site with no `ae.lock` locks no block pack.
      assertEquals(Map.of(), sentMasks(sandbox));
    }
  }

  @Test
  void refusesWithTheFindingsOfTheBlockPackReadBeforeAnyRequest() throws IOException {
    for (ApplyMode mode : ApplyMode.values()) {
      try (var sandbox = new ScriptedMod();
          var live = new ScriptedMod()) {
        servers.agreeing(
            plans.registry,
            sandbox,
            live,
            state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
        files.write("ae.lock", MISSING_LOCK);

        Map<String, String> before = files.files();

        // The read follows step 1 and comes before every request, so a
        // dry run is refused the same way.
        assertEquals(
            List.of("AE8006 missing"), refusal(apply(site, planId, "sandbox", mode)), mode.name());

        assertEquals(List.of(), sandbox.requests(), mode.name());
        assertEquals(List.of(), live.requests(), mode.name());
        assertEquals(before, files.files(), mode.name());
      }
    }
  }

  @Test
  void readsNoBlockPackDataForAPlanThatStepOneRefuses() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
      files.write("ae.lock", MISSING_LOCK);

      // The read is made for a plan step 1 accepts, so a plan id with no directory is
      // refused as unknown rather than for the lock.
      assertEquals(
          List.of("AE5006 unknown"),
          refusal(apply(site, "p-0000000000000000", "sandbox", ApplyMode.APPLY)));
    }
  }

  // A site that locks one component, not a block pack, whose entry's class initializer throws.
  private static final Path THROWING =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "check", "landed-component-locked", "site");

  @Test
  void readsTheBlockPackDataOfASiteWithoutLoadingAComponent() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      for (String file :
          List.of(
              "ae.lock",
              ".ae/components/f7481a1de1c607c5c9275952849ce520cb090c74e99f0bb725201f10b508dfd4.jar")) {
        Path target = site.resolve(file);
        Files.createDirectories(target.getParent());
        Files.copy(THROWING.resolve(file), target);
      }

      // The block pack read reads data only: loading the component would fault the
      // apply, and a component that is no block pack gives no mask.
      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      assertEquals(Map.of(), sentMasks(sandbox));
    }
  }
}
