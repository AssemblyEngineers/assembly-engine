package org.assemblyengine.build.fixtures;

import tools.jackson.databind.JsonNode;

/// A chunk coordinate within a single dimension.
record FixtureChunk(long cx, long cz) {
  private static final int WIDTH = 16;

  // Place ranking also reads bodies their schemas reject. Only x and z locate a chunk.
  static boolean hasHorizontalCoordinates(JsonNode at) {
    return at.isArray()
        && at.size() == 3
        && at.get(0).isIntegralNumber()
        && at.get(2).isIntegralNumber();
  }

  static FixtureChunk containing(long x, long z) {
    return new FixtureChunk(Math.floorDiv(x, WIDTH), Math.floorDiv(z, WIDTH));
  }

  boolean withinRange(long farthest) {
    return Math.abs(cx) <= farthest && Math.abs(cz) <= farthest;
  }

  String json() {
    return "[" + cx + "," + cz + "]";
  }
}
