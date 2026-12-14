package org.assemblyengine.engine.store;

import java.math.BigInteger;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotRuns;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Reads a stored snapshot's complete schema before checking its chunks, so a schema refusal takes
/// precedence over a chunk violation. Stored snapshots have no limit on their chunk count.
final class SnapshotFile {
  private static final List<String> MEMBERS =
      List.of("box", "chunks", "dimension", "height", "min_y", "tick");
  private static final List<String> AREA_MEMBERS = List.of("count_x", "count_z", "cx", "cz");
  private static final List<String> CHUNK_MEMBERS = List.of("chunk", "status");
  private static final List<String> OK_MEMBERS = List.of("biomes", "palette", "runs");
  private static final List<String> BIOMES_MEMBERS = List.of("palette", "runs");
  private static final int COLUMN_CELLS = 16 * 16;
  private static final int HEIGHT_STEP = 16;
  private static final int MAX_FRAME_CHUNKS = 2_112;

  private SnapshotFile() {}

  /// The stored chunk's wire status, including a chunk with known cells.
  enum Status {
    OK,
    UNGENERATED,
    UNREADABLE,
    UNSAFE
  }

  /// The snapshot's vertical span.
  private record Vertical(long minY, long height) {}

  /// The members shared by every chunk of the snapshot.
  record Header(String dimension, long tick, Vertical vertical, Snapshot.Area box) {}

  /// A chunk whose members satisfy the schema, before the chunk rules are checked.
  sealed interface Chunk permits Present, Missing {
    /// The chunk coordinates, validated against the schema.
    ChunkPos pos();
  }

  /// The biomes of a chunk as the schema reads them: ids and the flat run numbers.
  record RawBiomes(List<String> palette, LongBuffer counts) {}

  /// A chunk with its complete palette and sequence of run numbers, and its biomes when it has
  /// them.
  record Present(ChunkPos pos, List<Content> palette, LongBuffer counts, Optional<RawBiomes> biomes)
      implements Chunk {}

  /// A chunk whose cells remain unknown.
  record Missing(ChunkPos pos, ChunkStatus status) implements Chunk {}

  /// Reads the schema completely, then checks the chunks in their stored order.
  static StoredSnapshot read(Tree root) {
    return read(root, Source.STORED);
  }

  /// Reads the schema of a frame of a stream completely, then checks its chunks. A frame is a
  /// stored snapshot that also holds `biomes` on each `ok` chunk and at most 2,112 chunks, as the
  /// answer of a mod of the current protocol does.
  static StoredSnapshot readFrame(Tree root) {
    return read(root, Source.FRAME);
  }

  /// Where the snapshot being read came from, which decides what its schema requires.
  private enum Source {
    /// A file of the store, which may be from before biomes.
    STORED,
    /// A frame of a stream from a mod of the current protocol.
    FRAME
  }

  /// Reads the schema of a snapshot of a source completely, then checks its chunks in their order.
  private static StoredSnapshot read(Tree root, Source source) {
    root.object(MEMBERS, List.of());
    Header header = header(root);
    Tree listed = root.member("chunks");
    List<Chunk> entries = listed.array(1).stream().map(entry -> chunk(entry, source)).toList();
    if (source == Source.FRAME && entries.size() > MAX_FRAME_CHUNKS) {
      throw listed.mismatch("must hold at most 2,112 chunks");
    }

    return checked(header, entries);
  }

  /// Checks the chunks whose schema was read against the box and the chunk rules, in their order.
  static StoredSnapshot checked(Header header, List<Chunk> entries) {
    Snapshot.Area box = header.box();
    if (entries.size() != (long) box.countX() * box.countZ()) {
      throw broken("/chunks must hold every chunk of the box once");
    }

    BigInteger cells =
        BigInteger.valueOf(COLUMN_CELLS).multiply(BigInteger.valueOf(header.vertical().height()));
    BigInteger biomeCells =
        BigInteger.valueOf(4).multiply(BigInteger.valueOf(header.vertical().height()));
    var chunks = new ArrayList<SnapshotChunk>();
    for (int i = 0; i < entries.size(); i++) {
      chunks.add(checkedChunk(entries.get(i), i, box, new Cells(cells, biomeCells)));
    }
    biomesOnAllOrNone(chunks);

    return new StoredSnapshot(
        header.dimension(),
        header.tick(),
        header.vertical().minY(),
        header.vertical().height(),
        box,
        chunks);
  }

  /// Reads the dimension, tick, vertical span and box in their schema-check order.
  static Header header(Tree root) {
    String dimension = root.member("dimension").resourceId();
    long tick = root.member("tick").integerBetween(0, Long.MAX_VALUE);
    long minY = root.member("min_y").integer();
    Tree heightMember = root.member("height");
    long height = heightMember.integer();
    if (!(height >= HEIGHT_STEP && height % HEIGHT_STEP == 0)) {
      throw heightMember.mismatch("must be a multiple of 16, at least 16");
    }

    Snapshot.Area box = area(root.member("box"));
    return new Header(dimension, tick, new Vertical(minY, height), box);
  }

  /// Reads the box and applies the ranges of its coordinates and counts, which a manifest's tile
  /// boxes share.
  static Snapshot.Area area(Tree box) {
    box.object(AREA_MEMBERS, List.of());
    int cx = box.member("cx").intValue();
    int cz = box.member("cz").intValue();
    int countX = box.member("count_x").intValue();
    int countZ = box.member("count_z").intValue();

    return box.build(() -> new Snapshot.Area(cx, cz, countX, countZ));
  }

  /// Reads one chunk into the case selected by its status.
  private static Chunk chunk(Tree entry, Source source) {
    entry.object(CHUNK_MEMBERS, OK_MEMBERS);
    ChunkPos pos = chunkPos(entry.member("chunk"));
    Status status = status(entry.member("status"));

    return switch (status) {
      case OK -> {
        if (source == Source.FRAME && entry.optional("biomes").isEmpty()) {
          throw entry.mismatch("must hold biomes when its status is ok");
        }

        List<Content> palette =
            entry.member("palette").array(1).stream().map(Contents::read).toList();
        LongBuffer counts = counts(entry);

        yield new Present(
            pos, palette, counts, entry.optional("biomes").map(SnapshotFile::rawBiomes));
      }
      case UNGENERATED -> missing(entry, pos, ChunkStatus.UNGENERATED);
      case UNREADABLE -> missing(entry, pos, ChunkStatus.UNREADABLE);
      case UNSAFE -> missing(entry, pos, ChunkStatus.UNSAFE);
    };
  }

  /// Reads the biomes of a chunk against the schema: a palette of ids and the run numbers.
  private static RawBiomes rawBiomes(Tree biomes) {
    biomes.object(BIOMES_MEMBERS, List.of());
    List<String> palette =
        biomes.member("palette").array(1).stream().map(Tree::resourceId).toList();
    return new RawBiomes(palette, counts(biomes));
  }

  /// Checks every run number against the schema before the pair and palette checks.
  private static LongBuffer counts(Tree entry) {
    long[] numbers =
        entry.member("runs").array(2).stream()
            .mapToLong(number -> number.integerBetween(0, Long.MAX_VALUE))
            .toArray();
    return LongBuffer.wrap(numbers);
  }

  /// Reads a chunk whose cells remain unknown.
  private static Missing missing(Tree entry, ChunkPos pos, ChunkStatus status) {
    if (entry.optional("palette").isPresent()
        || entry.optional("runs").isPresent()
        || entry.optional("biomes").isPresent()) {
      throw entry.mismatch(
          "must hold no cells or biomes when its status is not ok, since its cells are unknown");
    }

    return new Missing(pos, status);
  }

  /// Parses the wire status once into its closed set.
  static Status status(Tree node) {
    return switch (node.string()) {
      case "ok" -> Status.OK;
      case "ungenerated" -> Status.UNGENERATED;
      case "unreadable" -> Status.UNREADABLE;
      case "unsafe" -> Status.UNSAFE;
      default -> throw node.mismatch("must be ok, ungenerated, unreadable or unsafe");
    };
  }

  /// Checks a chunk's position before its cells, preserving the first chunk violation.
  private static SnapshotChunk checkedChunk(
      Chunk chunk, int index, Snapshot.Area box, Cells cells) {
    ChunkPos pos = chunk.pos();
    String at = "/chunks/" + index;
    if (pos.cx() != (long) box.cx() + index % box.countX()
        || pos.cz() != (long) box.cz() + index / box.countX()) {
      throw broken(at + "/chunk must be the chunk of the box at this place in the order");
    }

    return switch (chunk) {
      case Missing missing -> new SnapshotChunk.Missing(pos, missing.status());
      case Present present -> okChunk(present, at, cells);
    };
  }

  /// How many cells and how many biome cells each `ok` chunk of the snapshot covers.
  private record Cells(BigInteger cells, BigInteger biomeCells) {}

  /// Checks the run pairs, palette indices, model constraints and covered height in that order.
  private static SnapshotChunk.Ok okChunk(Present chunk, String at, Cells expected) {
    SnapshotRuns runs = runs(chunk.counts(), at + "/runs");

    SnapshotChunk.Ok result;
    try {
      result =
          new SnapshotChunk.Ok(
              chunk.pos(),
              chunk.palette(),
              runs,
              chunk.biomes().map(biomes -> biomesOf(biomes, at, expected.biomeCells())));
    } catch (IllegalArgumentException e) {
      throw new Abort(chunkRefusal(at + " " + e.getMessage()), e);
    }

    if (!runs.covered().equals(expected.cells())) {
      throw broken(at + "/runs must cover exactly the cells of the chunk");
    }

    return result;
  }

  /// Pairs the run numbers of the member, checking each index fits a palette index.
  private static SnapshotRuns runs(LongBuffer counts, String member) {
    if (counts.limit() % 2 != 0) {
      throw broken(member + " must be pairs of a palette index and a count");
    }

    return SnapshotRuns.of(
        counts.limit() / 2,
        i -> {
          int index = 2 * i;
          long value = counts.get(index);
          if (value > Integer.MAX_VALUE) {
            throw broken(member + "/" + index + " must be an index of the palette");
          }
          return (int) value;
        },
        i -> counts.get(2 * i + 1));
  }

  /// Checks the biomes of a chunk: the palette and runs by the rules of the model, then that the
  /// runs cover exactly the chunk's biome cells.
  private static Biomes biomesOf(RawBiomes raw, String at, BigInteger biomeCells) {
    String member = at + "/biomes";
    SnapshotRuns runs = runs(raw.counts(), member + "/runs");
    Biomes biomes;
    try {
      biomes = new Biomes(raw.palette(), runs);
    } catch (IllegalArgumentException e) {
      throw new Abort(chunkRefusal(member + " " + e.getMessage()), e);
    }

    if (!runs.covered().equals(biomeCells)) {
      throw broken(member + "/runs must cover exactly the biome cells of the chunk");
    }

    return biomes;
  }

  /// A stored snapshot holds biomes on every `ok` chunk or on none.
  private static void biomesOnAllOrNone(List<SnapshotChunk> chunks) {
    boolean decided = false;
    boolean wanted = false;
    for (int i = 0; i < chunks.size(); i++) {
      if (chunks.get(i) instanceof SnapshotChunk.Ok ok) {
        boolean has = ok.biomes().isPresent();
        if (decided && has != wanted) {
          throw broken("/chunks/" + i + "/biomes must be on every ok chunk or on none of them");
        }

        decided = true;
        wanted = has;
      }
    }
  }

  private static Abort broken(String reason) {
    return new Abort(chunkRefusal(reason));
  }

  private static Refusal chunkRefusal(String reason) {
    return new Refusal(Cause.INVALID_CHUNKS, reason);
  }

  /// Reads a chunk position, `[cx, cz]`.
  static ChunkPos chunkPos(Tree node) {
    List<Tree> axes = node.array();
    if (axes.size() != 2) {
      throw node.mismatch("must be a pair of chunk coordinates");
    }

    int cx = axes.get(0).intValue();
    int cz = axes.get(1).intValue();

    return node.build(() -> new ChunkPos(cx, cz));
  }
}
