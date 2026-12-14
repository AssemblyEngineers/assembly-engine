package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Reads cells from a server: one `GET /v1/snapshot` for each region of 32 by 32 chunks that holds
/// one of them, over the smallest box of chunks that holds that region's cells, so a box is never
/// more than 1,024 chunks. The regions go in ascending order of z and then x.
final class RegionReads {
  private static final int REGION_CHUNKS = 32;

  private RegionReads() {}

  /// What a caller does with the cells of one region and the answer that holds them.
  @FunctionalInterface
  interface Comparison<C> {
    /// Compares the cells of a region with what the answer holds.
    void compare(List<C> cells, SnapshotView answer);
  }

  /// The region of 32 by 32 chunks that holds a chunk.
  private record Region(long rx, long rz) {
    private static final Comparator<Region> ORDER =
        Comparator.comparingLong(Region::rz).thenComparingLong(Region::rx);
  }

  /// Reads the cells and gives each region's cells and answer to `comparison`. Returns the findings
  /// of the first answer that cannot be used, after which no region is read, or none.
  static <C> List<Finding> read(
      Servers.Server target,
      String dimension,
      Iterable<C> cells,
      Function<C, Position> position,
      Comparison<C> comparison)
      throws EngineIoException {
    var regions = new TreeMap<Region, List<C>>(Region.ORDER);
    for (C cell : cells) {
      Position at = position.apply(cell);
      regions
          .computeIfAbsent(
              new Region(
                  Math.floorDiv(chunk(at.x()), REGION_CHUNKS),
                  Math.floorDiv(chunk(at.z()), REGION_CHUNKS)),
              _ -> new ArrayList<>())
          .add(cell);
    }

    for (List<C> inRegion : regions.values()) {
      Snapshot.Area box = readBox(inRegion, position);
      switch (Answers.snapshot(target, dimension, box)) {
        case Outcome.Refused<Snapshot> refused -> {
          return refused.findings();
        }
        case Outcome.Done<Snapshot> read -> comparison.compare(inRegion, view(read.value()));
      }
    }

    return List.of();
  }

  /// The chunk coordinate of a cell coordinate.
  private static long chunk(long coordinate) {
    return Math.floorDiv(coordinate, Coordinates.CHUNK_SIZE);
  }

  /// The smallest box of chunks that holds the chunk of each of the cells.
  private static <C> Snapshot.Area readBox(List<C> cells, Function<C, Position> position) {
    long minX = Long.MAX_VALUE;
    long minZ = Long.MAX_VALUE;
    long maxX = Long.MIN_VALUE;
    long maxZ = Long.MIN_VALUE;

    for (C cell : cells) {
      Position at = position.apply(cell);
      long cx = chunk(at.x());
      long cz = chunk(at.z());
      minX = Math.min(minX, cx);
      minZ = Math.min(minZ, cz);
      maxX = Math.max(maxX, cx);
      maxZ = Math.max(maxZ, cz);
    }

    return new Snapshot.Area(
        Math.toIntExact(minX),
        Math.toIntExact(minZ),
        Math.toIntExact(maxX - minX + 1),
        Math.toIntExact(maxZ - minZ + 1));
  }

  /// The answer as a view of its cells.
  private static SnapshotView view(Snapshot answer) {
    return WorldFaults.view(StoredSnapshot.of(answer));
  }
}
