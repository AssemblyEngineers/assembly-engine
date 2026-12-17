package org.assemblyengine.sync.mod.v1_20_1;

import java.util.Comparator;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.assemblyengine.sync.core.game.ChunkRecord;

/// Keeps the chunks of a transaction loaded with the game's own chunk tickets.
///
/// A ticket keeps a chunk loaded without forceloading it, and it ends with [#release], never on a
/// timer. The core retains a chunk only when its saved record decodes and its eight neighbors are
/// full, so the load reads a record and generates nothing; this class still refuses to ask for a
/// chunk whose record is not full, so that a broken rule cannot make the game create terrain. Every
/// method MUST run on the server thread.
final class Tickets {
  // A distance of 0 is the lowest level at which a chunk is fully loaded, which needs no chunk
  // beyond the ones the core checked.
  private static final int DISTANCE = 0;
  private static final TicketType<ChunkPos> RETAIN =
      TicketType.create("assembly_sync", Comparator.comparingLong(ChunkPos::toLong));

  private final ChunkStore chunks;

  Tickets(ChunkStore chunks) {
    this.chunks = chunks;
  }

  /// Loads the chunk and keeps it loaded until [#release]. Its entities load over the next ticks. A
  /// load that throws lets its ticket go first, since the core releases only a chunk it holds,
  /// which is one this returned for.
  void retain(ServerLevel level, int cx, int cz) {
    if (chunks.recordOf(level, cx, cz) != ChunkRecord.FULL) {
      throw new IllegalStateException("a chunk was retained whose saved record is not full");
    }

    var pos = new ChunkPos(cx, cz);
    var source = level.getChunkSource();
    source.addRegionTicket(RETAIN, pos, DISTANCE, pos);

    boolean loaded = false;
    try {
      source.getChunk(cx, cz, ChunkStatus.FULL, true);
      loaded = true;
    } finally {
      if (!loaded) {
        source.removeRegionTicket(RETAIN, pos, DISTANCE, pos);
      }
    }
  }

  /// Lets a chunk that [#retain] kept go.
  void release(ServerLevel level, int cx, int cz) {
    var pos = new ChunkPos(cx, cz);
    level.getChunkSource().removeRegionTicket(RETAIN, pos, DISTANCE, pos);
  }

  /// Whether the entities of the chunk are loaded. The game asks for them once the chunk is full
  /// and takes them in its own tick, so a chunk retained in this tick is not ready yet.
  boolean entitiesLoaded(ServerLevel level, int cx, int cz) {
    return level.areEntitiesLoaded(ChunkPos.asLong(cx, cz));
  }
}
