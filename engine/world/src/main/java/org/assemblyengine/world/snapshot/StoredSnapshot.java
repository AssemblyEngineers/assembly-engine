package org.assemblyengine.world.snapshot;

import java.math.BigInteger;
import java.util.List;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;

/// A stored snapshot a reader accepted: the box of chunks it covers and every chunk, ascending by
/// cz and then by cx, each either read in full or holding no cells. It is the protocol's `Snapshot`
/// without that model's limit of 2,112 chunks. Read on its own it is the one tile of itself, and a
/// manifest lists such snapshots as the tiles of a tiled snapshot.
///
/// @param dimension the dimension's resource location
/// @param tick the tick the mod read the snapshot's first chunk in
/// @param minY the lowest y of the dimension
/// @param height the count of y layers, a multiple of 16
/// @param box the chunks the snapshot covers
/// @param chunks every chunk of the box once, ascending by cz and then by cx
public record StoredSnapshot(
    String dimension,
    long tick,
    long minY,
    long height,
    Snapshot.Area box,
    List<SnapshotChunk> chunks)
    implements SnapshotTiles {
  /// The layers in a step of height.
  private static final int LAYERS = 16;

  /// Copies the chunks, and refuses what the view of a snapshot would read wrongly: a height that
  /// is not a multiple of 16 of at least 16, chunks that are not those of the box once each in
  /// order, and an `ok` chunk whose runs do not count exactly its cells.
  ///
  /// @throws IllegalArgumentException when the snapshot breaks one of those rules
  public StoredSnapshot {
    chunks = List.copyOf(chunks);
    if (height < LAYERS || height % LAYERS != 0) {
      throw new IllegalArgumentException(
          "the height " + height + " must be a multiple of 16, at least 16");
    }
    if (chunks.size() != (long) box.countX() * box.countZ()) {
      throw new IllegalArgumentException("the chunks are not every chunk of " + box + " once");
    }

    BigInteger cells =
        BigInteger.valueOf(height)
            .multiply(BigInteger.valueOf(Coordinates.CHUNK_SIZE * Coordinates.CHUNK_SIZE));
    for (int i = 0; i < chunks.size(); i++) {
      ChunkPos chunk = chunks.get(i).chunk();
      if (chunk.cx() != (long) box.cx() + i % box.countX()
          || chunk.cz() != (long) box.cz() + i / box.countX()) {
        throw new IllegalArgumentException(
            chunk + " is not the chunk of " + box + " at " + i + " in the order of cz and cx");
      }
      if (chunks.get(i) instanceof SnapshotChunk.Ok ok && !ok.runData().covered().equals(cells)) {
        throw new IllegalArgumentException("the runs of " + chunk + " do not count its cells");
      }
    }
  }

  /// The snapshot a server answered, which is the same box of chunks.
  public static StoredSnapshot of(Snapshot snapshot) {
    return new StoredSnapshot(
        snapshot.dimension(),
        snapshot.tick(),
        snapshot.minY(),
        snapshot.height(),
        snapshot.box(),
        snapshot.chunks());
  }

  /// This snapshot alone.
  @Override
  public List<StoredSnapshot> tiles() {
    return List.of(this);
  }
}
