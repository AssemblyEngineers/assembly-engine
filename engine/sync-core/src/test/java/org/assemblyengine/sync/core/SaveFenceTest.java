package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.junit.jupiter.api.Test;

/// Pins the chunk-save fence: a chunk is held from the write until the flush that holds its journal
/// line is confirmed.
class SaveFenceTest {
  private static final ChunkPos ORIGIN = new ChunkPos(0, 0);
  private static final ChunkPos NEXT = new ChunkPos(1, 0);

  @Test
  void holdsOnlyTheChunksOfTheDimensionItWasGiven() {
    var fence = new SaveFence();

    fence.hold(FakeGame.OVERWORLD, List.of(ORIGIN));

    assertTrue(fence.holds(FakeGame.OVERWORLD, 0, 0));
    assertFalse(fence.holds(FakeGame.OVERWORLD, 1, 0));
    assertFalse(fence.holds(FakeGame.OVERWORLD, 0, 1));
    assertFalse(fence.holds(FakeGame.NETHER, 0, 0));
  }

  @Test
  void aChunkHeldTwiceStaysHeldUntilReleasedTwice() {
    var fence = new SaveFence();
    fence.hold(FakeGame.OVERWORLD, List.of(ORIGIN, NEXT));
    fence.hold(FakeGame.OVERWORLD, List.of(ORIGIN));

    fence.release(FakeGame.OVERWORLD, List.of(ORIGIN, NEXT));

    assertTrue(fence.holds(FakeGame.OVERWORLD, 0, 0));
    assertFalse(fence.holds(FakeGame.OVERWORLD, 1, 0));

    fence.release(FakeGame.OVERWORLD, List.of(ORIGIN));

    assertFalse(fence.holds(FakeGame.OVERWORLD, 0, 0));
  }

  @Test
  void releasingAChunkThatWasNotHeldIsABrokenInvariant() {
    var fence = new SaveFence();

    assertThrows(
        IllegalStateException.class, () -> fence.release(FakeGame.OVERWORLD, List.of(ORIGIN)));
  }
}
