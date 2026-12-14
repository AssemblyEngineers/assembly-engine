package org.assemblyengine.build.fixtures;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/// The units over the reach limit in request order, and those that exceed it only by reach.
record TransactionUnitReach(List<String> overLimit, Set<String> reachOnly) {
  // The contract states this limit in prose, since it applies to a unit's reach, not its size.
  static final int CHUNK_LIMIT = 1024;

  // Half the widest entity box the mod moves out of a cell that becomes solid.
  private static final long REACH_COLUMNS = 8;

  static TransactionUnitReach classify(JsonNode units, long farthest) {
    var overLimit = new ArrayList<String>();
    var reachOnly = new HashSet<String>();
    for (int i = 0; i < units.size(); i++) {
      ChunkFootprint footprint = footprint(units.get(i), farthest);
      if (footprint.reachable() > CHUNK_LIMIT) {
        String member = "/units/" + i;
        overLimit.add(member);
        if (footprint.occupied() <= CHUNK_LIMIT) {
          reachOnly.add(member);
        }
      }
    }
    return new TransactionUnitReach(List.copyOf(overLimit), Set.copyOf(reachOnly));
  }

  private static ChunkFootprint footprint(JsonNode unit, long farthest) {
    var occupied = new HashSet<FixtureChunk>();
    var reachable = new HashSet<FixtureChunk>();
    for (int i = 0; i < unit.size(); i++) {
      JsonNode at = unit.path(i).path("at");
      if (FixtureChunk.hasHorizontalCoordinates(at)) {
        long x = at.get(0).asLong();
        long z = at.get(2).asLong();
        occupied.add(FixtureChunk.containing(x, z));
        addReach(reachable, x, z, farthest);
      }
    }
    return new ChunkFootprint(occupied.size(), reachable.size());
  }

  // Limit the expansion to ChunkCoordinate. Occupied chunks are counted independently so a
  // reach-only case proves that counting the request's own chunks would miss the refusal.
  private static void addReach(Set<FixtureChunk> reachable, long x, long z, long farthest) {
    FixtureChunk min = FixtureChunk.containing(x - REACH_COLUMNS, z - REACH_COLUMNS);
    FixtureChunk max = FixtureChunk.containing(x + REACH_COLUMNS, z + REACH_COLUMNS);
    for (long cz = min.cz(); cz <= max.cz(); cz++) {
      for (long cx = min.cx(); cx <= max.cx(); cx++) {
        var chunk = new FixtureChunk(cx, cz);
        if (chunk.withinRange(farthest)) {
          reachable.add(chunk);
        }
      }
    }
  }

  private record ChunkFootprint(int occupied, int reachable) {}
}
