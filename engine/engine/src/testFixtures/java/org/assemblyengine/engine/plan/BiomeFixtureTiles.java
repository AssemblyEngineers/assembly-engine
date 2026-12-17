package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotRuns;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.assemblyengine.world.snapshot.TiledSnapshot;

/// The stored tiles shared by worker capture and planning replay in the biome cases.
public final class BiomeFixtureTiles {
  private static final int MIN_Y = -64;
  private static final int HEIGHT = 16;
  private static final int CHUNK_SIDE = 16;
  private static final String DIMENSION = "minecraft:overworld";

  private BiomeFixtureTiles() {}

  /// Opens the fixture tiles as the retained world supplied to a solver.
  public static CapturedWorld captured(JsonValue value) {
    return selection(value)
        .map(SnapshotView::new)
        .map(CapturedPhysics::world)
        .orElseGet(CapturedPhysics::absentWorld);
  }

  /// Builds the selected snapshot without filling gaps between tiles.
  static Optional<SnapshotTiles> selection(JsonValue value) {
    if (value == JsonNull.NULL) return Optional.empty();
    var tiles = array(value).stream().map(BiomeFixtureTiles::biomeTile).toList();
    long tick = 0;
    return Optional.of(
        tiles.size() == 1
            ? tiles.getFirst()
            : new TiledSnapshot(DIMENSION, tick, MIN_Y, HEIGHT, tiles));
  }

  /// Decodes a one-chunk fixture tile and validates its runs using the wire model.
  private static StoredSnapshot biomeTile(JsonValue raw) {
    var fields = array(raw);
    int x = Math.toIntExact(integer(fields.get(0)));
    int z = Math.toIntExact(integer(fields.get(1)));
    var chunk = new ChunkPos(x, z);
    SnapshotChunk entry =
        fields.get(2) == JsonNull.NULL
            ? new SnapshotChunk.Missing(chunk, ChunkStatus.UNGENERATED)
            : filledChunk(chunk, text(fields.get(2)), fields.get(3));

    int one = 1;
    long tick = 0;
    var area = new Snapshot.Area(x, z, one, one);
    return StoredSnapshot.of(new Snapshot(DIMENSION, tick, MIN_Y, HEIGHT, area, List.of(entry)));
  }

  /// Fills a chunk with one block, independent of its optionally captured biomes.
  private static SnapshotChunk filledChunk(ChunkPos chunk, String block, JsonValue rawBiomes) {
    var biome =
        rawBiomes == JsonNull.NULL ? Optional.<Biomes>empty() : Optional.of(biomes(rawBiomes));
    int first = 0;
    int oneRun = 1;
    var runs = SnapshotRuns.of(oneRun, _ -> first, _ -> HEIGHT * CHUNK_SIDE * CHUNK_SIDE);
    return new SnapshotChunk.Ok(chunk, List.of(new Content.Plain(block, Map.of())), runs, biome);
  }

  /// Reads the captured biome palette and its flattened run pairs.
  private static Biomes biomes(JsonValue raw) {
    var data = array(raw);
    var palette = array(data.get(0)).stream().map(SolverInputSites::text).toList();
    var pairs = array(data.get(1));
    var runs = new ArrayList<SnapshotChunk.Run>();
    for (int i = 0; i < pairs.size(); i += 2) {
      int index = Math.toIntExact(integer(pairs.get(i)));
      runs.add(new SnapshotChunk.Run(index, integer(pairs.get(i + 1))));
    }
    return new Biomes(palette, runs);
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }
}
