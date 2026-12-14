package org.assemblyengine.sync.protocol;

import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// A chunk, `[cx, cz]`, in chunk coordinates.
///
/// @param cx the chunk x coordinate, within 1,875,000 of zero
/// @param cz the chunk z coordinate, within 1,875,000 of zero
public record ChunkPos(int cx, int cz) {
  /// Refuses a coordinate more than 1,875,000 from zero.
  public ChunkPos {
    Rules.chunkCoordinate(cx, "/0");
    Rules.chunkCoordinate(cz, "/1");
  }

  /// The chunk as the array the wire holds.
  JsonValue toJson() {
    return Out.integers(cx, cz);
  }

  /// Reads a chunk from the two integers of an array.
  static ChunkPos read(Node node) {
    List<Node> axes = node.array(2);
    int cx = axes.get(0).intValue();
    int cz = axes.get(1).intValue();

    return node.build(() -> new ChunkPos(cx, cz));
  }

  /// Orders two chunks by cz, then cx, the order of `forceloaded` and of a snapshot's chunks.
  static int compareZx(ChunkPos a, ChunkPos b) {
    int order = Integer.compare(a.cz, b.cz);
    return order != 0 ? order : Integer.compare(a.cx, b.cx);
  }
}
