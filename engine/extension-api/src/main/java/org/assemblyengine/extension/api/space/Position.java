package org.assemblyengine.extension.api.space;

/// A cell of the world, by its block coordinates. Positions order by y, then z, then x, so a sorted
/// collection of them walks a layer one row at a time.
///
/// @param x the x coordinate
/// @param y the y coordinate
/// @param z the z coordinate
public record Position(long x, long y, long z) implements Comparable<Position> {
  // A record's own hash is close to 961x + 31y + z, so a box narrow on x and long on z, such as a
  // north-south road and the ground under it, holds millions of cells on a few thousand hash codes.
  // A hash map then crowds its cells into a few bins, and a bin that crowded only becomes a tree
  // ordered by `compareTo`, which still costs more than a spread hash. Each axis gets its own large
  // odd multiplier, so no shape of box lines its cells up on one hash code.
  @Override
  public int hashCode() {
    long mixed = x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL + z * 0x165667B19E3779F9L;
    return (int) (mixed ^ (mixed >>> 32));
  }

  // A component cannot declare a `Comparator` or implement `Comparable`, so a `TreeMap` keyed by
  // positions needs the order here. It is equal to zero only for an equal position.
  @Override
  public int compareTo(Position other) {
    int byY = Long.compare(y, other.y);
    if (byY != 0) {
      return byY;
    }

    int byZ = Long.compare(z, other.z);
    return byZ != 0 ? byZ : Long.compare(x, other.x);
  }
}
