package org.assemblyengine.sync.protocol;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;

/// The answer to `GET /v1/snapshot` and a frame of the snapshot stream: a box of chunks at the
/// dimension's full height.
///
/// @param dimension the dimension's resource location
/// @param tick the game time of the tick in which the mod read the first chunk
/// @param minY the lowest y of the dimension
/// @param height the count of y layers, a multiple of 16
/// @param box the box as the request named it
/// @param chunks every chunk of the box once, ascending by cz and then by cx
public record Snapshot(
    String dimension, long tick, long minY, long height, Area box, List<SnapshotChunk> chunks) {
  private static final List<String> MEMBERS =
      List.of("box", "chunks", "dimension", "height", "min_y", "tick");
  private static final List<String> CHUNK_MEMBERS = List.of("chunk", "status");
  private static final List<String> OK_MEMBERS = List.of("biomes", "palette", "runs");
  private static final String OK = "ok";
  private static final int COLUMN_CELLS = 16 * 16;

  /// Refuses a dimension that is not a resource location, a negative tick, a height that is not a
  /// multiple of 16, chunks that are not those of the box in order, an `ok` chunk whose runs do not
  /// cover its cells or whose biome runs do not cover its biome cells, and biomes on some `ok`
  /// chunks and not on all.
  public Snapshot {
    Rules.resourceId(dimension, "/dimension");
    Rules.tick(tick, "/tick");
    Rules.height(height, "/height");
    chunks = List.copyOf(chunks);
    Rules.sizeBetween(chunks, 1, Rules.MAX_CHUNKS, "/chunks");

    if (chunks.size() != (long) box.countX() * box.countZ()) {
      throw Violation.at("/chunks", "must hold every chunk of the box once");
    }

    BigInteger cells = BigInteger.valueOf(COLUMN_CELLS).multiply(BigInteger.valueOf(height));
    BigInteger biomeCells = BigInteger.valueOf(Biomes.cellsOf(height));
    for (int i = 0; i < chunks.size(); i++) {
      ChunkPos chunk = chunks.get(i).chunk();
      String at = "/chunks/" + i;
      if (chunk.cx() != (long) box.cx() + i % box.countX()
          || chunk.cz() != (long) box.cz() + i / box.countX()) {
        throw Violation.at(
            at + "/chunk", "must be the chunk of the box at this place in the order");
      }
      if (chunks.get(i) instanceof SnapshotChunk.Ok ok) {
        if (!ok.runData().covered().equals(cells)) {
          throw Violation.at(at + "/runs", "must cover exactly the cells of the chunk");
        }
        if (ok.biomes().isPresent() && !ok.biomes().get().runData().covered().equals(biomeCells)) {
          throw Violation.at(
              at + "/biomes/runs", "must cover exactly the biome cells of the chunk");
        }
      }
    }
    biomesOnAllOrNone(chunks);
  }

  /// A mod sends biomes on every `ok` chunk it reads or on none, and a stored snapshot is one of
  /// the two, so a snapshot that mixes them was edited.
  private static void biomesOnAllOrNone(List<SnapshotChunk> chunks) {
    boolean decided = false;
    boolean wanted = false;
    for (int i = 0; i < chunks.size(); i++) {
      if (chunks.get(i) instanceof SnapshotChunk.Ok ok) {
        boolean has = ok.biomes().isPresent();
        if (decided && has != wanted) {
          throw Violation.at(
              "/chunks/" + i + "/biomes",
              "must be on every ok chunk of the snapshot or on none of them");
        }
        decided = true;
        wanted = has;
      }
    }
  }

  /// The snapshot as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("dimension", Out.string(dimension))
        .put("tick", Out.integer(tick))
        .put("min_y", Out.integer(minY))
        .put("height", Out.integer(height))
        .put("box", box.toJson())
        .put("chunks", Out.array(chunks, Writers::snapshotChunk))
        .build();
  }

  /// The snapshot as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of a snapshot answer, which are canonical JSON.
  public static Parsed<Snapshot> read(byte[] body) {
    return Node.parse(body, Snapshot::read);
  }

  /// Reads the value of a snapshot answer.
  static Parsed<Snapshot> fromJson(JsonValue body) {
    return Node.parse(body, Snapshot::read);
  }

  /// Reads a snapshot from its object.
  private static Snapshot read(Node node) {
    node.object(MEMBERS, List.of());

    String dimension = node.member("dimension").string();
    long tick = node.member("tick").integer();
    long minY = node.member("min_y").integer();
    long height = node.member("height").integer();
    Area box = Area.read(node.member("box"));

    var chunks = new ArrayList<SnapshotChunk>();
    for (Node chunk : node.member("chunks").array()) {
      chunks.add(readChunk(chunk));
    }

    return node.build(() -> new Snapshot(dimension, tick, minY, height, box, chunks));
  }

  /// Reads a chunk: an `ok` one with a palette and runs and perhaps biomes, or one with another
  /// status and none of them.
  private static SnapshotChunk readChunk(Node node) {
    node.object(CHUNK_MEMBERS, OK_MEMBERS);

    ChunkPos chunk = ChunkPos.read(node.member("chunk"));
    Node status = node.member("status");
    if (!status.string().equals(OK)) {
      ChunkStatus missing = status.choice(ChunkStatus.values());
      for (String name : OK_MEMBERS) {
        if (node.has(name)) {
          throw node.member(name).violation("is not a member of a chunk that is not ok");
        }
      }

      return new SnapshotChunk.Missing(chunk, missing);
    }

    if (!node.has("palette") || !node.has("runs")) {
      throw node.violation("lacks a member that an ok chunk requires");
    }

    var palette = new ArrayList<Content>();
    for (Node content : node.member("palette").array()) {
      palette.add(Readers.content(content));
    }

    SnapshotRuns runs = runs(node.member("runs"));
    Optional<Biomes> biomes =
        node.has("biomes") ? Optional.of(readBiomes(node.member("biomes"))) : Optional.empty();

    return node.build(() -> new SnapshotChunk.Ok(chunk, palette, runs, biomes));
  }

  /// Reads the biomes of a chunk from their object.
  private static Biomes readBiomes(Node node) {
    node.object(List.of("palette", "runs"), List.of());

    var palette = new ArrayList<String>();
    for (Node biome : node.member("palette").array()) {
      palette.add(biome.string());
    }

    SnapshotRuns runs = runs(node.member("runs"));
    return node.build(() -> new Biomes(palette, runs));
  }

  /// Reads runs from the flat array that holds a palette index and a count for each.
  private static SnapshotRuns runs(Node flat) {
    List<Node> numbers = flat.array();
    if (numbers.size() % 2 != 0) {
      throw flat.violation("must be pairs of a palette index and a count");
    }
    return SnapshotRuns.of(
        numbers.size() / 2,
        i -> numbers.get(2 * i).intValue(),
        i -> numbers.get(2 * i + 1).integer());
  }

  /// The box of chunks a snapshot covers, as the request named it.
  ///
  /// @param cx the chunk x of the first chunk
  /// @param cz the chunk z of the first chunk
  /// @param countX the count of chunks toward positive x, from 1 to 2,112
  /// @param countZ the count of chunks toward positive z, from 1 to 2,112
  public record Area(int cx, int cz, int countX, int countZ) {
    private static final List<String> AREA_MEMBERS = List.of("count_x", "count_z", "cx", "cz");

    /// Refuses a chunk coordinate or a count outside the ranges of `ChunkCoordinate` and
    /// `ChunkCount`.
    public Area {
      Rules.chunkCoordinate(cx, "/cx");
      Rules.chunkCoordinate(cz, "/cz");
      Rules.chunkCount(countX, "/count_x");
      Rules.chunkCount(countZ, "/count_z");
    }

    /// The box as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("cx", Out.integer(cx))
          .put("cz", Out.integer(cz))
          .put("count_x", Out.integer(countX))
          .put("count_z", Out.integer(countZ))
          .build();
    }

    /// Reads a box from its object.
    static Area read(Node node) {
      node.object(AREA_MEMBERS, List.of());
      int cx = node.member("cx").intValue();
      int cz = node.member("cz").intValue();
      int countX = node.member("count_x").intValue();
      int countZ = node.member("count_z").intValue();

      return node.build(() -> new Area(cx, cz, countX, countZ));
    }
  }
}
