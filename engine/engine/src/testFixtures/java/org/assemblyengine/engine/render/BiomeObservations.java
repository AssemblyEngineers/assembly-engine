package org.assemblyengine.engine.render;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.render.asset.BiomeColors;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawing;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotRuns;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Builds test inputs and exposes actual biome and drawing observations.
public final class BiomeObservations {
  private BiomeObservations() {}

  /// Whether a drawing has quads, and the tint of its first quad when it does.
  public record Tint(boolean quads, int tint) {}

  /// The snapshot view's biome at a position in a fixture chunk.
  public static Optional<String> biomeAt(JsonObject chunk, long x, long y, long z) {
    var coordinates = array(chunk, "chunk");
    int cx = (int) integer(coordinates.get(0));
    int cz = (int) integer(coordinates.get(1));
    long height = integer(chunk.members().get("height"));
    long minY = integer(chunk.members().get("min_y"));
    String status = ((JsonString) chunk.members().get("status")).value();

    SnapshotChunk found;
    if (status.equals("ok")) {
      Optional<Biomes> biomes = Optional.empty();
      if (chunk.members().get("biomes") instanceof JsonObject given) {
        var palette = new ArrayList<String>();
        array(given, "palette").forEach(id -> palette.add(((JsonString) id).value()));
        var runs = new ArrayList<SnapshotChunk.Run>();
        List<JsonValue> flat = array(given, "runs");
        for (int i = 0; i < flat.size(); i += 2) {
          runs.add(new SnapshotChunk.Run((int) integer(flat.get(i)), integer(flat.get(i + 1))));
        }
        biomes = Optional.of(new Biomes(palette, runs));
      }
      var stone = new Content.Plain("minecraft:stone", Map.of());
      found =
          new SnapshotChunk.Ok(
              new ChunkPos(cx, cz),
              List.of(stone),
              SnapshotRuns.copyOf(List.of(new SnapshotChunk.Run(0, 256 * height))),
              biomes);
    } else {
      found =
          new SnapshotChunk.Missing(
              new ChunkPos(cx, cz), ChunkStatus.valueOf(status.toUpperCase(Locale.ROOT)));
    }
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld",
            0,
            minY,
            height,
            new Snapshot.Area(cx, cz, 1, 1),
            List.of(found));
    return new SnapshotView(snapshot).biomeAt(new Position(x, y, z));
  }

  /// The first face tint produced for a block and its surrounding biomes. A block a tile draws only
  /// as the liquid it holds, such as water, has no face of its own, so its tint is the water color
  /// of its cell.
  public static Tint tint(
      JsonObject entries,
      Map<String, byte[]> archive,
      Map<String, byte[]> files,
      String block,
      String own,
      String below) {
    var colors = BiomeColors.of(BiomeColors.entriesOf(entries), archive);
    var drawings = new SceneDrawings(files, colors);
    var cell = new CellBiomes(biome(own), biome(below));
    Content content = content(block);
    if (drawings.of(content, cell) instanceof SceneDrawing.Quads quads) {
      var faces = quads.quads(SceneDetail.EVERY_QUAD);
      if (faces.isEmpty()) {
        // Only the two blocks that are nothing but their water have no face, so any other block
        // with none reports that it has no quads.
        return isOnlyWater(content)
            ? new Tint(true, drawings.waterColor(cell))
            : new Tint(false, -1);
      }
      return new Tint(true, faces.getFirst().tint());
    }
    return new Tint(false, -1);
  }

  private static boolean isOnlyWater(Content content) {
    return content.block().equals("minecraft:water")
        || content.block().equals("minecraft:bubble_column");
  }

  private static Optional<String> biome(String id) {
    return id.equals("-") ? Optional.empty() : Optional.of(id);
  }

  /// A snapshot of a grass floor in the desert, surrounded by air.
  public static byte[] desertSnapshot() {
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var air = new Content.Plain("minecraft:air", Map.of());
    var runs =
        List.of(
            new SnapshotChunk.Run(0, 256L * 64),
            new SnapshotChunk.Run(1, 256),
            new SnapshotChunk.Run(0, 256L * 319));
    var biomes = new Biomes(List.of("minecraft:desert"), List.of(new SnapshotChunk.Run(0, 1536)));
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(air, grass), runs, biomes);
    return new Snapshot(
            "minecraft:overworld", 0, -64, 384, new Snapshot.Area(0, 0, 1, 1), List.of(chunk))
        .toBytes();
  }

  /// A block and its properties from a face fixture.
  private static Content content(String text) {
    int open = text.indexOf('[');
    if (open < 0) {
      return new Content.Plain(text, Map.of());
    }
    var properties = new TreeMap<String, String>();
    for (String property : text.substring(open + 1, text.length() - 1).split(",", -1)) {
      properties.put(
          property.substring(0, property.indexOf('=')),
          property.substring(property.indexOf('=') + 1));
    }
    return new Content.Plain(text.substring(0, open), properties);
  }

  private static List<JsonValue> array(JsonObject object, String name) {
    return ((JsonArray) object.members().get(name)).elements();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }
}
