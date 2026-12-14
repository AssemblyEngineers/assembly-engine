package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// Ensures chunk and biome runs retain no per-run objects, including when supplied as a list.
class SnapshotRunsTest {
  @Test
  void blockAndBiomeRunViewsRejectReplacement() {
    var original = new SnapshotChunk.Run(0, 32);
    var replacement = new SnapshotChunk.Run(0, 1);
    var runs = List.of(original);
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(new Content.Plain("a:air", Map.of())), runs);
    var biomes = new Biomes(List.of("a:plains"), runs);

    for (var view : List.of(chunk.runs(), biomes.runs())) {
      assertThrows(UnsupportedOperationException.class, () -> view.set(0, replacement));
      assertEquals(original, view.get(0));
    }
    assertEquals(original.count(), chunk.runData().count(0));
    assertEquals(original.count(), biomes.runData().count(0));
  }

  @Test
  void bothPalettesRetainPrimitiveRunStorageIndependentOfTheInput() {
    int runCount = 65_536;
    long longCount = 1L + Integer.MAX_VALUE;
    var source = new ArrayList<SnapshotChunk.Run>(runCount);
    for (int i = 0; i < runCount; i++) source.add(new SnapshotChunk.Run(i % 2, longCount + i));

    var biomes = new Biomes(List.of("a:plains", "a:hills"), source);
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(new Content.Plain("a:air", Map.of()), new Content.Plain("a:stone", Map.of())),
            source);
    source.clear();

    for (SnapshotRuns packed : List.of(chunk.runData(), biomes.runData())) {
      assertEquals(runCount, packed.size());
      for (int i = 0; i < runCount; i++) {
        assertEquals(i % 2, packed.paletteIndex(i));
        assertEquals(longCount + i, packed.count(i));
      }
      // No backing list, run objects or boxed numbers can hide behind the compact list view.
      for (var field : packed.getClass().getDeclaredFields()) {
        if (Modifier.isStatic(field.getModifiers())) continue;
        Class<?> type = field.getType();
        assertTrue(
            type.isPrimitive() || (type.isArray() && type.getComponentType().isPrimitive()),
            field.getName());
      }
    }
  }
}
