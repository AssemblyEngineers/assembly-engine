package org.assemblyengine.engine.plan.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.WorldFault;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.assemblyengine.world.snapshot.TiledSnapshot;
import org.junit.jupiter.api.Test;

/// Pins that a broken invariant of the world module reaches the command line as the engine's fault,
/// with the invariant and the message the world gave it, and that nothing else is changed.
class WorldFaultsTest {
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  private static StoredSnapshot tile(int cx) {
    return new StoredSnapshot(
        "minecraft:overworld",
        0,
        0,
        16,
        new Snapshot.Area(cx, 0, 1, 1),
        List.of(
            new SnapshotChunk.Ok(
                new ChunkPos(cx, 0), List.of(STONE), List.of(new SnapshotChunk.Run(0, 4096)))));
  }

  @Test
  void aViewOfTilesThatShareAChunkIsTheEngineFaultTheWorldNamed() {
    var shared = new TiledSnapshot("minecraft:overworld", 0, 0, 16, List.of(tile(0), tile(0)));

    EngineFault fault = assertThrows(EngineFault.class, () -> WorldFaults.view(shared));

    assertEquals("tiles-share-no-chunk", fault.invariant());
    assertEquals("ChunkPos[cx=0, cz=0] is in two tiles", fault.getMessage());
    assertInstanceOf(WorldFault.class, fault.getCause());
  }

  @Test
  void aViewOfTilesThatShareNoChunkReadsTheirCells() {
    var tiled = new TiledSnapshot("minecraft:overworld", 0, 0, 16, List.of(tile(0), tile(1)));

    assertEquals(Optional.of(STONE), WorldFaults.view(tiled).read(new Position(17, 3, 2)));
  }

  @Test
  void aWorldFaultBecomesAnEngineFaultWithItsInvariantAndMessage() {
    var thrown = new WorldFault("an-invariant", "what broke");

    EngineFault fault =
        assertThrows(
            EngineFault.class,
            () ->
                WorldFaults.engine(() -> {
                  throw thrown;
                }));

    assertEquals("an-invariant", fault.invariant());
    assertEquals("what broke", fault.getMessage());
    assertSame(thrown, fault.getCause());
  }

  @Test
  void anyOtherExceptionAndAnyValuePassThroughUnchanged() {
    var other = new IllegalStateException("not the world's");

    assertSame(
        other,
        assertThrows(
            IllegalStateException.class,
            () ->
                WorldFaults.engine(() -> {
                  throw other;
                })));
    assertEquals("value", WorldFaults.engine(() -> "value"));
  }
}
