package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.assemblyengine.sync.protocol.RegistryFixtures.blockEntity;
import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;

/// Publishes apply plans and retains the registry and staging option used to compile them.
final class ApplyPlans {
  static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [15, 15, 15]
        }
      }
      """;
  static final String FLOOR =
      """
      cells floor {
        box = {
          min = [0, 0, 0]
          max = [1, 0, 0]
        }
        block = "BLOCK"
      }
      """;
  static final Registry.States NO_STATES = new Registry.States(Map.of(), Map.of());

  static final String SHED =
      """
      protection shed {
        box = {
          min = [5, 0, 5]
          max = [6, 1, 6]
        }
      }
      """;

  private final ApplyFiles files;
  // The registry dump the plan was compiled against, which the sandbox answers with unless a test
  // gives it another.
  Registry registry;
  // The `--stage` the plans are made with, none unless a test gives one.
  OptionalInt stage = OptionalInt.empty();

  ApplyPlans(ApplyFiles files) {
    this.files = files;
  }

  // Plans the floor of two cells with `--stage 1`, so each cell is a stage of its own.
  String planInTwoStages() throws IOException {
    stage = OptionalInt.of(1);

    String planId = publish();
    var plan = files.readPlan(planId);

    assertEquals(2, plan.staging().orElseThrow().stages().size());

    return planId;
  }

  // The registry dump of the plan with the block registered as the family.
  Registry registering(String block, Registry.Family family) {
    var blocks = new TreeMap<>(registry.blocks());
    blocks.put(block, family);
    return new Registry(registry.game(), registry.mods(), blocks);
  }

  // The registry dump of the plan without the block.
  Registry without(String block) {
    var blocks = new TreeMap<>(registry.blocks());
    blocks.remove(block);
    return new Registry(registry.game(), registry.mods(), blocks);
  }

  // Plans a floor of the block over a snapshot of air, and returns the plan's id.
  String plan(String block) throws IOException {
    files.write("site.ae", SITE);
    files.write("floor.ae", FLOOR.replace("BLOCK", block));

    return publish();
  }

  // Plans the site as it is over a snapshot of air, and returns the plan's id.
  String publish() throws IOException {
    return publish("minecraft:air");
  }

  // Plans the site as it is over a snapshot that holds the block in every cell, and returns the
  // plan's id. The planner checks only the blocks a cell is set to against the registry dump, so
  // the block need not be listed in it.
  String publish(String ground) throws IOException {
    return publish(ground, "minecraft:overworld");
  }

  // Plans the site as it is over a snapshot of the dimension that holds the block in every cell,
  // and returns the plan's id. The site's dimension must be the snapshot's.
  String publish(String ground, String dimension) throws IOException {
    var content = new Content.Plain(ground, Map.of());
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(content), List.of(new SnapshotChunk.Run(0, 256 * 16)));

    return publish(
        new Snapshot(dimension, 1728000, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));
  }

  // Plans the site as it is over the snapshot, and returns the plan's id. Short grass stands on the
  // cell below it.
  String publish(Snapshot snapshot) throws IOException {
    return publish(snapshot, Map.of());
  }

  String publish(Snapshot snapshot, Map<String, Registry.Family> additionalBlocks)
      throws IOException {
    var standing = List.of(new Registry.Rule(Registry.Direction.DOWN, Map.of()));
    var grass =
        family(NO_STATES, new Registry.Traits(false, standing, List.of(), List.of(), false, false));

    var blocks =
        new TreeMap<>(
            Map.of(
                "minecraft:air", family(NO_STATES),
                "minecraft:stone", family(NO_STATES),
                "minecraft:chest", family(NO_STATES, blockEntity()),
                "minecraft:water", family(NO_STATES),
                "minecraft:grass", grass));
    blocks.putAll(additionalBlocks);
    registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);

    String snapshotDigest = files.store(StoredKind.SNAPSHOT, snapshot.toBytes());
    String registryDigest = files.store(StoredKind.REGISTRY, registry.toBytes());

    var planner = new Planner(files.site(), Fingerprint.of(new byte[0]).text());
    var snapshotName = new DigestPrefix(snapshotDigest);
    var registryName = new DigestPrefix(registryDigest);
    var outcome =
        stage.isPresent()
            ? planner.plan(snapshotName, registryName, stage.getAsInt())
            : planner.plan(snapshotName, registryName);

    return ((Outcome.Done<Planned>) outcome).value().planId();
  }

  // Plans a floor from [0, 0, 0] to [1, 0, 0] that adopts its cells in place, over a chunk whose
  // cell at [0, 0, 0] is stone and whose others are air: the plan confirms [0, 0, 0] and writes
  // [1, 0, 0].
  String planAdoptingFloor() throws IOException {
    files.write("floor.ae", FLOOR.replace("BLOCK\"", "minecraft:stone\"\n  adopt = in_place"));

    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(STONE, AIR),
            List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 256 * 16 - 1)));

    String id = publish(snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));
    var plan = files.readPlan(id);

    assertEquals(
        List.of(new PlanReading.Confirm(new Position(0, 0, 0), STONE, "floor")),
        plan.cells().confirms());
    assertEquals(1, plan.cells().units().size());

    return id;
  }
}
