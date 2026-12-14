package org.assemblyengine.extension.api.space;

/// A side of a cell, the way a support condition names the neighbor a cell leans on. `DOWN` lowers
/// y by 1 and `UP` raises it, `NORTH` lowers z and `SOUTH` raises it, and `WEST` lowers x and
/// `EAST` raises it.
public enum Side {
  /// The cell below.
  DOWN,
  /// The cell above.
  UP,
  /// The cell toward lower z.
  NORTH,
  /// The cell toward higher x.
  EAST,
  /// The cell toward higher z.
  SOUTH,
  /// The cell toward lower x.
  WEST
}
