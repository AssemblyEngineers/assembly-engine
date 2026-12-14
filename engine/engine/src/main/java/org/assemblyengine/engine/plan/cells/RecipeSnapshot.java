package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.integer;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.assemblyengine.world.snapshot.TiledSnapshot;

/// Stored tile encoding, independent of the protocol frame's chunk limit.
final class RecipeSnapshot {
  private RecipeSnapshot() {}

  /// Whether the checkpoint captured one stored snapshot or a tiled view.
  private enum Kind {
    STORED,
    TILED;

    /// Refuses an unknown snapshot kind.
    static Kind read(Tree node) {
      return switch (node.string()) {
        case "stored" -> STORED;
        case "tiled" -> TILED;
        default -> throw node.mismatch("has an unknown snapshot kind");
      };
    }
  }

  /// Preserves the kind, manifest metadata and ordered tiles.
  static JsonValue write(SnapshotTiles snapshot) {
    return new JsonObject(
        Map.of(
            "kind",
            string(snapshot instanceof StoredSnapshot ? "stored" : "tiled"),
            "dimension",
            string(snapshot.dimension()),
            "tick",
            integer(snapshot.tick()),
            "min_y",
            integer(snapshot.minY()),
            "height",
            integer(snapshot.height()),
            "tiles",
            array(snapshot.tiles(), RecipeSnapshot::tile)));
  }

  /// Writes a stored tile in the format its existing reader accepts.
  private static JsonValue tile(StoredSnapshot tile) {
    Snapshot.Area box = tile.box();
    return new JsonObject(
        Map.of(
            "dimension",
            string(tile.dimension()),
            "tick",
            integer(tile.tick()),
            "min_y",
            integer(tile.minY()),
            "height",
            integer(tile.height()),
            "box",
            new JsonObject(
                Map.of(
                    "cx",
                    integer(box.cx()),
                    "cz",
                    integer(box.cz()),
                    "count_x",
                    integer(box.countX()),
                    "count_z",
                    integer(box.countZ()))),
            "chunks",
            array(tile.chunks(), RecipeSnapshot::chunk)));
  }

  /// Writes known cells or the reason their chunk is unknown.
  private static JsonValue chunk(SnapshotChunk chunk) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(
        "chunk", new JsonArray(List.of(integer(chunk.chunk().cx()), integer(chunk.chunk().cz()))));
    switch (chunk) {
      case SnapshotChunk.Missing missing ->
          members.put("status", string(missing.status().name().toLowerCase(java.util.Locale.ROOT)));
      case SnapshotChunk.Ok ok -> {
        members.put("status", string("ok"));
        members.put("palette", array(ok.palette(), RecipeSnapshot::content));
        members.put("runs", runs(ok.runs()));
        ok.biomes().ifPresent(biomes -> members.put("biomes", biomes(biomes)));
      }
    }
    return new JsonObject(members);
  }

  /// Writes the protocol's optional-payload content shape.
  private static JsonValue content(org.assemblyengine.sync.protocol.Content content) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("block", string(content.block()));
    members.put("properties", RecipeJson.strings(content.properties()));
    content.optionalPayload().ifPresent(payload -> members.put("payload", string(payload)));
    return new JsonObject(members);
  }

  /// Writes the protocol's flat pairs of palette index and count.
  private static JsonValue runs(List<SnapshotChunk.Run> runs) {
    var flat = new ArrayList<JsonValue>();
    for (var run : runs) {
      flat.add(integer(run.paletteIndex()));
      flat.add(integer(run.count()));
    }
    return new JsonArray(flat);
  }

  private static JsonValue biomes(Biomes biomes) {
    return new JsonObject(
        Map.of(
            "palette", array(biomes.palette(), RecipeJson::string), "runs", runs(biomes.runs())));
  }

  /// Validates tile contents, metadata and overlap before returning a view.
  static SnapshotTiles read(Tree node) {
    node.object(List.of("kind", "dimension", "tick", "min_y", "height", "tiles"), List.of());
    Kind kind = Kind.read(node.member("kind"));
    List<StoredSnapshot> tiles =
        node.member("tiles").array(1).stream().map(RecipeSnapshot::readTile).toList();
    return view(node, kind, tiles);
  }

  /// Validates the members of a snapshot read from a stream, without its tiles, together with the
  /// tiles decoded from it, as [#read(Tree)] validates the snapshot whole.
  static SnapshotTiles read(Tree members, List<StoredSnapshot> tiles) {
    members.object(List.of("kind", "dimension", "tick", "min_y", "height"), List.of());
    return view(members, Kind.read(members.member("kind")), tiles);
  }

  /// The members of a snapshot, or of the recipe holding one, read from a stream: every member as a
  /// value except the tiles, which are decoded.
  record Streamed(JsonObject members, List<StoredSnapshot> tiles) {}

  /// Reads the snapshot member whose opening brace is the stream's current token: its tiles decoded
  /// straight from the bytes the stream reads, and every other member as a value. It gives nothing
  /// when the tiles are not an array of snapshots that each follow the store's rules.
  static Optional<Streamed> stream(byte[] bytes, CanonicalStream stream)
      throws CanonicalStream.NotCanonical {
    var members = new LinkedHashMap<String, JsonValue>();
    List<StoredSnapshot> tiles = List.of();
    for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
      String key = stream.string();
      Token value = stream.next();
      if (!key.equals("tiles")) {
        members.put(key, stream.value());
        continue;
      }

      Optional<List<StoredSnapshot>> read =
          value == Token.START_ARRAY ? tiles(bytes, stream) : Optional.empty();
      if (read.isEmpty()) return Optional.empty();
      tiles = read.orElseThrow();
    }
    return Optional.of(new Streamed(new JsonObject(members), tiles));
  }

  /// Decodes the tiles after the opening bracket of their array, each by the store's rules.
  private static Optional<List<StoredSnapshot>> tiles(byte[] bytes, CanonicalStream stream)
      throws CanonicalStream.NotCanonical {
    var tiles = new ArrayList<StoredSnapshot>();
    for (Token token = stream.next(); token != Token.END_ARRAY; token = stream.next()) {
      Optional<StoredSnapshot> tile =
          token == Token.START_OBJECT ? StoreReader.readSnapshot(bytes, stream) : Optional.empty();
      if (tile.isEmpty()) return Optional.empty();
      tiles.add(tile.orElseThrow());
    }
    return Optional.of(tiles);
  }

  /// Checks that no two tiles share a chunk, then that a stored snapshot is its one tile.
  private static SnapshotTiles view(Tree node, Kind kind, List<StoredSnapshot> tiles) {
    var chunks = new LinkedHashSet<org.assemblyengine.sync.protocol.ChunkPos>();
    for (StoredSnapshot tile : tiles) {
      for (SnapshotChunk chunk : tile.chunks()) {
        if (!chunks.add(chunk.chunk())) throw node.mismatch("has overlapping tiles");
      }
    }
    String dimension = node.member("dimension").resourceId();
    long tick = node.member("tick").integerBetween(0, Long.MAX_VALUE);
    long minY = node.member("min_y").integer();
    long height = node.member("height").integer();
    return switch (kind) {
      case STORED -> {
        if (tiles.size() != 1) throw node.mismatch("needs exactly one stored tile");
        StoredSnapshot tile = tiles.getFirst();
        if (!tile.dimension().equals(dimension)
            || tile.tick() != tick
            || tile.minY() != minY
            || tile.height() != height) throw node.mismatch("does not match its stored tile");
        yield tile;
      }
      case TILED -> node.build(() -> new TiledSnapshot(dimension, tick, minY, height, tiles));
    };
  }

  /// Delegates stored tile validation to the store reader.
  private static StoredSnapshot readTile(Tree node) {
    byte[] bytes = CanonicalJson.write(node.value());
    String name = StoredKind.SNAPSHOT.fileName(StoreReader.digest(bytes));
    return switch (StoreReader.readSnapshot(name, bytes)) {
      case Reading.Accepted<?> accepted ->
          (StoredSnapshot)
              ((org.assemblyengine.engine.store.SnapshotLoad) accepted.value()).snapshot();
      case Reading.Refused<?> refused ->
          throw node.mismatch("has an invalid stored tile: " + refused.refusal().reason());
    };
  }
}
