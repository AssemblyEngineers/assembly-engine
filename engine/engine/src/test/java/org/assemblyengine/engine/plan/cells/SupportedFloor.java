package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;

import java.util.List;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// One origin chunk, 16 layers from y 0, with stone on the lowest layer and air above.
final class SupportedFloor {
  private SupportedFloor() {}

  static StoredSnapshot snapshot() {
    var palette = List.of(STONE, AIR);
    var runs = List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 256 * 15));

    return PlanData.snapshot(
        0, 0, 1, 1, List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs)));
  }
}
