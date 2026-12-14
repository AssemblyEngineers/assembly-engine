package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// The cells of a snapshot laid out one by one, so a test can do to a copy of a world what a
/// transaction does to the real one and read the copy back as a snapshot. It stands in for the sync
/// mod's executor in tests that have no game: it writes a cell only where the cell holds the
/// content the transaction expects, as the mod does, and it is a copy, so nothing a test does to it
/// reaches a world.
final class WorldImage {
  private static final int CHUNK_SIZE = 16;

  private final Snapshot shape;
  private final Map<ChunkPos, Content[]> cells = new LinkedHashMap<>();

  /// The cells of every chunk of the snapshot, which must all be `ok`.
  WorldImage(Snapshot snapshot) {
    this.shape = snapshot;

    for (SnapshotChunk chunk : snapshot.chunks()) {
      var ok = (SnapshotChunk.Ok) chunk;
      var laid = new Content[Math.toIntExact(CHUNK_SIZE * CHUNK_SIZE * snapshot.height())];
      int next = 0;

      for (SnapshotChunk.Run run : ok.runs()) {
        Arrays.fill(
            laid, next, next + Math.toIntExact(run.count()), ok.palette().get(run.paletteIndex()));
        next += Math.toIntExact(run.count());
      }

      cells.put(ok.chunk(), laid);
    }
  }

  private int index(Position at) {
    long layer = at.y() - shape.minY();
    return Math.toIntExact(
        (layer * CHUNK_SIZE + Math.floorMod(at.z(), CHUNK_SIZE)) * CHUNK_SIZE
            + Math.floorMod(at.x(), CHUNK_SIZE));
  }

  private Content[] chunkOf(Position at) {
    var chunk =
        new ChunkPos(
            Math.toIntExact(Math.floorDiv(at.x(), CHUNK_SIZE)),
            Math.toIntExact(Math.floorDiv(at.z(), CHUNK_SIZE)));
    Content[] laid = cells.get(chunk);
    if (laid == null) {
      throw new AssertionError(at + " is outside the image");
    }

    return laid;
  }

  /// The content of a cell.
  Content at(Position at) {
    return chunkOf(at)[index(at)];
  }

  /// Sets a cell, whatever it held. This is how a test makes a copy of a world that differs.
  void set(Position at, Content content) {
    chunkOf(at)[index(at)] = content;
  }

  /// Does what the mod does with a transaction that ends `done`: every cell is written, and a cell
  /// that does not hold what the transaction expects is a failure of the test, since the mod would
  /// have failed the transaction.
  void execute(TransactionRequest request) {
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (!at(cell.at()).equals(cell.expect())) {
          throw new AssertionError(cell.at() + " does not hold what the transaction expects");
        }
      }
    }

    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        set(cell.at(), cell.write());
      }
    }
  }

  /// The image as a snapshot read at the tick, with the palettes and runs the snapshot form gives.
  Snapshot snapshot(long tick) {
    var chunks = new ArrayList<SnapshotChunk>();

    for (Map.Entry<ChunkPos, Content[]> chunk : cells.entrySet()) {
      var palette = new ArrayList<Content>();
      var runs = new ArrayList<SnapshotChunk.Run>();
      int previous = -1;

      for (Content content : chunk.getValue()) {
        int at = palette.indexOf(content);
        if (at < 0) {
          at = palette.size();
          palette.add(content);
        }

        if (at == previous) {
          SnapshotChunk.Run last = runs.removeLast();
          runs.add(new SnapshotChunk.Run(at, last.count() + 1));
        } else {
          runs.add(new SnapshotChunk.Run(at, 1));
        }
        previous = at;
      }

      chunks.add(new SnapshotChunk.Ok(chunk.getKey(), palette, runs));
    }

    return new Snapshot(shape.dimension(), tick, shape.minY(), shape.height(), shape.box(), chunks);
  }
}
