package org.assemblyengine.sync.core;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import org.assemblyengine.sync.protocol.ChunkPos;

/// The chunk-save fence: it names the chunks that hold a write whose journal flush is not yet
/// confirmed, and a game MUST NOT save such a chunk to disk.
///
/// A write that reached disk before its journal line could not be undone after a crash, so the
/// chunk stays unsaved, and the game keeps it loaded, until the flush is confirmed. The game
/// version module asks [#holds] from its chunk save.
public final class SaveFence {
  /// A chunk of a dimension.
  private record Fenced(String dimension, ChunkPos chunk) {}

  private final Map<Fenced, Integer> holds = new LinkedHashMap<>();

  SaveFence() {}

  /// Whether a save of the chunk must wait. May be called from any thread.
  public synchronized boolean holds(String dimension, int cx, int cz) {
    return holds.containsKey(new Fenced(dimension, new ChunkPos(cx, cz)));
  }

  /// Fences the chunks, once more for a chunk that is fenced already.
  synchronized void hold(String dimension, Collection<ChunkPos> chunks) {
    for (ChunkPos chunk : chunks) {
      holds.merge(new Fenced(dimension, chunk), 1, Integer::sum);
    }
  }

  /// Lets go of the chunks once, so a chunk fenced twice stays fenced.
  synchronized void release(String dimension, Collection<ChunkPos> chunks) {
    for (ChunkPos chunk : chunks) {
      var key = new Fenced(dimension, chunk);
      Integer count = holds.get(key);
      if (count == null) {
        throw new IllegalStateException("a chunk was released that the fence did not hold");
      }
      if (count == 1) {
        holds.remove(key);
      } else {
        holds.put(key, count - 1);
      }
    }
  }
}
