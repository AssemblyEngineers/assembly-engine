package org.assemblyengine.engine.command;

import java.math.BigInteger;

/// What `ae query` is asked for: the cells of a box, in cell coordinates and inclusive of both
/// corners, from the stored snapshot a selector names.
///
/// @param snapshot the selector of the stored snapshot or manifest
/// @param min the lowest corner, which is no greater than the highest on any axis
/// @param max the highest corner
public record BoxQuery(DigestPrefix snapshot, Corner min, Corner max) {
  /// The most cells a box may hold. A run holds at least one cell, so this bounds the answer.
  public static final long MAX_CELLS = 262_144;

  /// Refuses a lowest corner that is greater than the highest on some axis.
  public BoxQuery {
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
      throw new IllegalArgumentException("the lowest corner is no greater than the highest");
    }
  }

  /// A corner of a box: a cell, with each coordinate in the range of a 32-bit integer.
  ///
  /// @param x the cell's x
  /// @param y the cell's y
  /// @param z the cell's z
  public record Corner(int x, int y, int z) {
    @Override
    public String toString() {
      return x + "," + y + "," + z;
    }
  }

  /// The count of cells in the box, worked out as the product of the lengths of its three sides
  /// without overflow: a box of the whole range of every axis holds 2 to the 96 cells.
  public BigInteger cells() {
    return length(min.x(), max.x())
        .multiply(length(min.y(), max.y()))
        .multiply(length(min.z(), max.z()));
  }

  /// Whether the box holds more cells than [#MAX_CELLS].
  public boolean tooLarge() {
    return cells().compareTo(BigInteger.valueOf(MAX_CELLS)) > 0;
  }

  /// The box as the finding that refuses it names it: the corners joined by two dots, each as its
  /// coordinates joined by commas.
  public String name() {
    return min + ".." + max;
  }

  private static BigInteger length(int low, int high) {
    return BigInteger.valueOf(high).subtract(BigInteger.valueOf(low)).add(BigInteger.ONE);
  }
}
