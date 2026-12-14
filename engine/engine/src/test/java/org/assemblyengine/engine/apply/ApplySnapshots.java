package org.assemblyengine.engine.apply;

import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;

/// Snapshot contents and routes used by apply tests.
final class ApplySnapshots {
  static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  private ApplySnapshots() {}

  // A chunk whose layer at y 0 is the content and whose 15 layers above are air.
  static SnapshotChunk layered(ChunkPos chunk, Content ground) {
    if (ground.equals(AIR)) {
      return new SnapshotChunk.Ok(chunk, List.of(AIR), List.of(new SnapshotChunk.Run(0, 256 * 16)));
    }
    return new SnapshotChunk.Ok(
        chunk,
        List.of(ground, AIR),
        List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 256 * 15)));
  }

  // A snapshot of the box with the chunks, ascending by cz and then by cx.
  static Snapshot snapshotOf(Snapshot.Area box, List<SnapshotChunk> chunks) {
    return new Snapshot("minecraft:overworld", 1728100, 0, 16, box, chunks);
  }

  // The request of a snapshot of a box of overworld chunks.
  static String snapshotRoute(int cx, int cz, int countX, int countZ) {
    // The dimension's colon is percent-encoded in the query.
    return "GET /v1/snapshot?dimension=minecraft%%3Aoverworld&cx=%d&cz=%d&count_x=%d&count_z=%d"
            .formatted(cx, cz, countX, countZ)
        + " Bearer sandbox-key";
  }
}
