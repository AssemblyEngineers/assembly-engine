package org.assemblyengine.world;

import static org.assemblyengine.sync.protocol.RegistryFixtures.family;

import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Small registries, chunks and snapshots for the tests of the world module, built from the wire
/// models so a test states only what it is about.
public final class WorldData {
  public static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  public static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  public static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());

  private WorldData() {}

  /// A registry of air, stone and dirt, none of them replaceable.
  public static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());

    return new Registry(
        "1.20.1",
        Map.of("minecraft", "1.20.1"),
        Map.of(
            "minecraft:air", family(none),
            "minecraft:stone", family(none),
            "minecraft:dirt", family(none)));
  }

  /// A chunk of the given height made only of air.
  public static SnapshotChunk air(int cx, int cz, long height) {
    return new SnapshotChunk.Ok(
        new ChunkPos(cx, cz), List.of(AIR), List.of(new SnapshotChunk.Run(0, 256 * height)));
  }

  /// A chunk that holds no cells.
  public static SnapshotChunk unsafe(int cx, int cz) {
    return new SnapshotChunk.Missing(new ChunkPos(cx, cz), ChunkStatus.UNSAFE);
  }

  /// A snapshot of 16 layers from y 0 over the chunks of the box, which are given in order.
  public static StoredSnapshot snapshot(
      int cx, int cz, int countX, int countZ, List<SnapshotChunk> chunks) {
    return new StoredSnapshot(
        "minecraft:overworld", 0, 0, 16, new Snapshot.Area(cx, cz, countX, countZ), chunks);
  }
}
