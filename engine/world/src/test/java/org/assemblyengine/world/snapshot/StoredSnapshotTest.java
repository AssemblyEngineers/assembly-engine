package org.assemblyengine.world.snapshot;

import static org.assemblyengine.world.WorldData.air;
import static org.assemblyengine.world.WorldData.unsafe;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.WorldData;
import org.junit.jupiter.api.Test;

/// Pins that a stored snapshot built from a server's answer holds each of the answer's members, and
/// that a stored snapshot refuses what its view would read wrongly: a height off the step of 16,
/// chunks that are not those of its box in order, and runs that do not count a chunk's cells.
class StoredSnapshotTest {
  private static StoredSnapshot stored(long height, Snapshot.Area box, List<SnapshotChunk> chunks) {
    return new StoredSnapshot("minecraft:overworld", 0, 0, height, box, chunks);
  }

  // An ok chunk whose runs, of the counts given, hold air and stone in turn.
  private static SnapshotChunk.Ok runs(int cx, int cz, long... counts) {
    var runs = new ArrayList<SnapshotChunk.Run>();
    for (int i = 0; i < counts.length; i++) {
      runs.add(new SnapshotChunk.Run(i % 2, counts[i]));
    }
    return new SnapshotChunk.Ok(
        new ChunkPos(cx, cz), List.of(WorldData.AIR, WorldData.STONE), runs);
  }

  @Test
  void holdsEachMemberOfTheSnapshotItWasMadeFrom() {
    List<SnapshotChunk> chunks = List.of(air(3, 5, 48), unsafe(4, 5));
    var answer =
        new Snapshot("minecraft:the_nether", 1200, -16, 48, new Snapshot.Area(3, 5, 2, 1), chunks);

    StoredSnapshot stored = StoredSnapshot.of(answer);

    assertEquals("minecraft:the_nether", stored.dimension());
    assertEquals(1200, stored.tick());
    assertEquals(-16, stored.minY());
    assertEquals(48, stored.height());
    assertEquals(new Snapshot.Area(3, 5, 2, 1), stored.box());
    assertEquals(chunks, stored.chunks());
  }

  @Test
  void refusesAHeightBelow16OrOffTheStepOf16() {
    var box = new Snapshot.Area(0, 0, 1, 1);

    assertDoesNotThrow(() -> stored(16, box, List.of(air(0, 0, 16))));
    assertThrows(IllegalArgumentException.class, () -> stored(0, box, List.of(unsafe(0, 0))));
    assertThrows(IllegalArgumentException.class, () -> stored(24, box, List.of(unsafe(0, 0))));
  }

  @Test
  void refusesChunksThatAreNotEveryChunkOfTheBoxOnce() {
    var box = new Snapshot.Area(0, 0, 2, 1);

    assertThrows(IllegalArgumentException.class, () -> stored(16, box, List.of(unsafe(0, 0))));
    assertThrows(
        IllegalArgumentException.class,
        () -> stored(16, box, List.of(unsafe(0, 0), unsafe(1, 0), unsafe(2, 0))));
  }

  @Test
  void takesTheChunksOfTheBoxByCzAndThenByCx() {
    var box = new Snapshot.Area(-1, 4, 2, 2);

    assertDoesNotThrow(
        () -> stored(16, box, List.of(unsafe(-1, 4), unsafe(0, 4), unsafe(-1, 5), unsafe(0, 5))));
    // By cx and then by cz.
    assertThrows(
        IllegalArgumentException.class,
        () -> stored(16, box, List.of(unsafe(-1, 4), unsafe(-1, 5), unsafe(0, 4), unsafe(0, 5))));
  }

  @Test
  void refusesAChunkOutOfItsPlaceOnEitherAxis() {
    var row = new Snapshot.Area(0, 0, 2, 1);
    var column = new Snapshot.Area(0, 0, 1, 2);

    assertThrows(
        IllegalArgumentException.class, () -> stored(16, row, List.of(unsafe(1, 0), unsafe(0, 0))));
    assertThrows(
        IllegalArgumentException.class,
        () -> stored(16, column, List.of(unsafe(0, 0), unsafe(0, 2))));
  }

  @Test
  void countsRunsBeyondTheSignedLongRangeExactly() {
    var box = new Snapshot.Area(0, 0, 1, 1);
    long height = 1L << 55;

    assertDoesNotThrow(() -> stored(height, box, List.of(runs(0, 0, Long.MAX_VALUE, 1))));
    assertThrows(
        IllegalArgumentException.class,
        () -> stored(height, box, List.of(runs(0, 0, Long.MAX_VALUE, 2))));
  }

  @Test
  void refusesAnOkChunkWhoseRunsDoNotCountItsCells() {
    var box = new Snapshot.Area(0, 0, 1, 1);

    assertDoesNotThrow(() -> stored(16, box, List.of(runs(0, 0, 4000, 96))));
    assertThrows(
        IllegalArgumentException.class, () -> stored(16, box, List.of(runs(0, 0, 4000, 95))));
    assertThrows(
        IllegalArgumentException.class, () -> stored(16, box, List.of(runs(0, 0, 4000, 97))));
    assertThrows(IllegalArgumentException.class, () -> stored(32, box, List.of(air(0, 0, 16))));
  }
}
