package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;

/// Reads a box of chunks into a snapshot: a chunk is `ok` when its saved record decodes and its
/// eight neighbors are already at full status, and otherwise it holds no cells.
///
/// The reader never asks the game to generate terrain or to forceload: the game interface has no
/// way to, and a chunk that is not `ok` is never read.
final class SnapshotReader {
  /// The largest chunk coordinate, the limit of a chunk position.
  static final int MAX_COORDINATE = 1_875_000;

  private final GameAccess game;
  private final ChunkSurvey survey;

  SnapshotReader(GameAccess game) {
    this.game = game;
    this.survey = new ChunkSurvey(game);
  }

  /// A chunk and the game time of the task that read it.
  private record Read(long tick, SnapshotChunk chunk) {}

  /// Reads every chunk of the box, ascending by cz and then by cx. Each chunk is its own
  /// server-thread task, so the server keeps ticking between chunks of a large box.
  Snapshot read(Info.Dimension dimension, Snapshot.Area box) {
    var records = new LinkedHashMap<ChunkPos, ChunkRecord>();
    var chunks = new ArrayList<SnapshotChunk>();
    long tick = 0;
    for (int dz = 0; dz < box.countZ(); dz++) {
      for (int dx = 0; dx < box.countX(); dx++) {
        var at = new ChunkPos(box.cx() + dx, box.cz() + dz);
        Read read = game.onServerThread(() -> readChunk(dimension, at, records));
        if (chunks.isEmpty()) {
          // The snapshot's tick is that of the tick in which the first chunk was read.
          tick = read.tick();
        }
        chunks.add(read.chunk());
      }
    }

    return new Snapshot(dimension.id(), tick, dimension.minY(), dimension.height(), box, chunks);
  }

  /// Reads one chunk inside a server-thread task, with the game time of that task.
  private Read readChunk(
      Info.Dimension dimension, ChunkPos at, Map<ChunkPos, ChunkRecord> records) {
    long tick = game.gameTime();
    ChunkRecord own = survey.recordOf(dimension.id(), at, records);
    SnapshotChunk chunk =
        switch (own) {
          case ABSENT -> new SnapshotChunk.Missing(at, ChunkStatus.UNGENERATED);
          case UNREADABLE -> new SnapshotChunk.Missing(at, ChunkStatus.UNREADABLE);
          // Only a neighbor that is not ready makes a chunk unsafe by the rules above. A chunk
          // whose own record is below full status is not ready either: reading it would show
          // terrain the game has yet to generate, and only generating it would settle that, which
          // is forbidden.
          case BELOW_FULL -> new SnapshotChunk.Missing(at, ChunkStatus.UNSAFE);
          case FULL -> readFull(dimension, at, records);
        };
    return new Read(tick, chunk);
  }

  /// Reads a chunk whose record is full: `ok` when its eight neighbors are full and its cells and
  /// biomes decode.
  private SnapshotChunk readFull(
      Info.Dimension dimension, ChunkPos at, Map<ChunkPos, ChunkRecord> records) {
    // Neighbors come first because they cost a status probe each. A chunk that is both unsafe and
    // unreadable is reported unsafe; the protocol does not order the two.
    if (!survey.neighborsAreFull(dimension.id(), at, records)) {
      return new SnapshotChunk.Missing(at, ChunkStatus.UNSAFE);
    }

    var cells = new RunEncoder<Content>();
    var biomes = new RunEncoder<String>();
    if (!game.readChunk(dimension.id(), at, cells, biomes)) {
      return new SnapshotChunk.Missing(at, ChunkStatus.UNREADABLE);
    }

    RunEncoder.Encoded<Content> contents = cells.finish();
    RunEncoder.Encoded<String> inBiomes = biomes.finish();
    return new SnapshotChunk.Ok(
        at, contents.palette(), contents.runs(), new Biomes(inBiomes.palette(), inBiomes.runs()));
  }
}
