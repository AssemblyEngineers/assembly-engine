package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/// Pins that a chunk's ticket never outlives a failed retain. The core holds a chunk only once
/// `retain` returned, and releases only what it holds, so a ticket that `retain` added and then
/// left behind when the load threw would keep the chunk loaded for good. The game's chunk source is
/// replaced by one that counts tickets and can fail the load, as the game does when it cannot load
/// the chunk it was asked for.
@ExtendWith(GameBootstrap.class)
class TicketsTest {
  private static final int CX = 3;
  private static final int CZ = 5;

  /// A chunk source that counts the region tickets and fails the load when told to. The test makes
  /// it without a constructor, so a factory sets the fields.
  static final class CountingChunkSource extends ServerChunkCache {
    LevelChunk loaded;
    List<ChunkPos> tickets;
    boolean failLoad;

    CountingChunkSource() {
      super(null, null, null, null, null, null, 0, 0, false, null, null, null);
    }

    @Override
    public <T> void addRegionTicket(TicketType<T> type, ChunkPos pos, int distance, T value) {
      tickets.add(pos);
    }

    @Override
    public <T> void removeRegionTicket(TicketType<T> type, ChunkPos pos, int distance, T value) {
      tickets.remove(pos);
    }

    @Override
    public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
      if (failLoad) {
        throw new IllegalStateException("Chunk not there when requested: " + x + "," + z);
      }
      return loaded;
    }

    // A chunk the game already holds reads as full, so the test needs no region file.
    @Override
    public LevelChunk getChunkNow(int x, int z) {
      return loaded;
    }
  }

  /// A level that answers only for its chunk source and for its dimension, the overworld. The test
  /// makes it without a constructor, so the source is set afterwards.
  static final class SourcedLevel extends ServerLevel {
    ServerChunkCache source;

    SourcedLevel() {
      super(null, null, null, null, null, null, null, false, 0L, List.of(), false, null);
    }

    @Override
    public ServerChunkCache getChunkSource() {
      return source;
    }

    @Override
    public ResourceKey<Level> dimension() {
      return Level.OVERWORLD;
    }
  }

  /// Makes an instance without running a constructor, since the game's need a running server.
  static <T> T allocate(Class<T> type) {
    try {
      Field field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
      field.setAccessible(true);
      Object unsafe = field.get(null);
      return type.cast(
          unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, type));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("the test could not make a " + type.getSimpleName(), e);
    }
  }

  static CountingChunkSource chunkSource(boolean failLoad) {
    CountingChunkSource source = allocate(CountingChunkSource.class);
    source.loaded = allocate(LevelChunk.class);
    source.tickets = new ArrayList<>();
    source.failLoad = failLoad;
    return source;
  }

  static SourcedLevel levelOver(CountingChunkSource source) {
    SourcedLevel level = allocate(SourcedLevel.class);
    level.source = source;
    return level;
  }

  @Test
  void aRetainedChunkHoldsOneTicketUntilItIsReleased() {
    var source = chunkSource(false);
    var level = levelOver(source);
    var tickets = new Tickets(new ChunkStore(null));

    tickets.retain(level, CX, CZ);

    assertEquals(List.of(new ChunkPos(CX, CZ)), source.tickets);

    tickets.release(level, CX, CZ);

    assertEquals(List.of(), source.tickets);
  }

  @Test
  void aLoadThatThrowsLeavesNoTicketBehind() {
    var source = chunkSource(true);
    var level = levelOver(source);
    var tickets = new Tickets(new ChunkStore(null));

    var thrown = assertThrows(IllegalStateException.class, () -> tickets.retain(level, CX, CZ));

    assertEquals("Chunk not there when requested: " + CX + "," + CZ, thrown.getMessage());
    assertEquals(List.of(), source.tickets, "the ticket the retain added is still there");
  }
}
